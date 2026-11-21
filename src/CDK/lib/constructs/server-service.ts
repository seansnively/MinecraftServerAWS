import * as cdk from 'aws-cdk-lib/core';
import * as ecs from 'aws-cdk-lib/aws-ecs';
import * as iam from 'aws-cdk-lib/aws-iam';
import * as logs from 'aws-cdk-lib/aws-logs';
import * as s3 from 'aws-cdk-lib/aws-s3';
import { Construct } from 'constructs';
import { SizePreset } from '../config/sizes';
import * as sns from 'aws-cdk-lib/aws-sns';
import { clusterNameFor, Compute, HOST_DATA_DIR, serviceNameFor } from './compute';
import { Images } from './images';
import { MINECRAFT_PORT } from './network';
import { paramPrefix, RuntimeConfig } from './runtime-config';
import { worldPrefix } from './storage';

export const RCON_PORT = 25575;
export const DATA_MOUNT = '/data';

/** Container names (also used by scripts, alarms and the dashboard). */
export const CONTAINERS = { restore: 'restore', minecraft: 'minecraft', backup: 'backup' } as const;

export interface GameSettings {
  readonly difficulty: string;
  readonly motd: string;
  readonly maxPlayers: number;
  readonly serverProperties: Record<string, string>;
}

export interface ServerServiceProps {
  readonly serverName: string;
  readonly compute: Compute;
  readonly images: Images;
  readonly bucket: s3.IBucket;
  readonly config: RuntimeConfig;
  readonly size: SizePreset;
  readonly game: GameSettings;
  readonly backups: { readonly intervalMinutes: number; readonly keepAuto: number };
  readonly alertTopic: sns.ITopic;
}

/**
 * The Minecraft task (host networking, one per instance) and the ECS service that runs it.
 *
 * Containers:
 *  1. `restore`   (sidecar image, init): renders whitelist/ops, restores the active world from S3, exits 0.
 *  2. `minecraft` (itzg mirror, essential): starts after restore SUCCESS. VERSION comes from SSM at task launch.
 *  3. `backup`    (sidecar image): starts once minecraft is HEALTHY. It does 15-min snapshots and metrics.
 *     Because it depends on minecraft, ECS stops it **first**, so it takes the final snapshot over RCON.
 *
 * The service starts at desiredCount 0. Schedules, scripts and runbooks change only that number.
 * Deploy while the server is stopped (`mc deploy` enforces this).
 */
export class ServerService extends Construct {
  public readonly taskDefinition: ecs.Ec2TaskDefinition;
  public readonly service: ecs.Ec2Service;
  public readonly logGroup: logs.LogGroup;
  public readonly taskRole: iam.Role;

  constructor(scope: Construct, id: string, props: ServerServiceProps) {
    super(scope, id);
    const { config, size } = props;

    this.logGroup = new logs.LogGroup(this, 'Logs', {
      logGroupName: `/minecraft/${props.serverName}`,
      retention: logs.RetentionDays.ONE_MONTH,
      removalPolicy: cdk.RemovalPolicy.DESTROY,
    });

    this.taskRole = new iam.Role(this, 'TaskRole', {
      assumedBy: new iam.ServicePrincipal('ecs-tasks.amazonaws.com'),
      description: `Minecraft ${props.serverName} task (restore/backup sidecar)`,
    });
    grantWorldAccess(this.taskRole, props.serverName, props.bucket, ['restore-key', 'snapshot-request']);
    props.alertTopic.grantPublish(this.taskRole);
    // Restore turns its own service off when it must refuse to start (downgrade guard, unrecoverable world).
    this.taskRole.addToPolicy(new iam.PolicyStatement({
      actions: ['ecs:UpdateService'],
      resources: [cdk.Stack.of(this).formatArn({
        service: 'ecs', resource: 'service', resourceName: `${clusterNameFor(props.serverName)}/${serviceNameFor(props.serverName)}`,
      })],
    }));

    this.taskDefinition = new ecs.Ec2TaskDefinition(this, 'Task', {
      networkMode: ecs.NetworkMode.HOST,
      taskRole: this.taskRole,
      volumes: [{ name: 'data', host: { sourcePath: HOST_DATA_DIR } }],
    });
    cdk.Validations.of(this.taskDefinition).acknowledge({
      id: 'AwsSolutions-ECS2',
      reason: 'Environment variables hold non-secret configuration; the RCON password and version come from ECS secrets.',
    });
    // ECS resolves SSM-backed secrets at task launch: the parameters must exist first.
    for (const p of config.parameters) {
      this.taskDefinition.node.addDependency(p.seed);
    }

    const sidecarEnv = {
      ...sidecarEnvironment(this, props.serverName, props.bucket, props.backups),
      CLUSTER_NAME: clusterNameFor(props.serverName),
      SERVICE_NAME: serviceNameFor(props.serverName),
      ALERT_TOPIC_ARN: props.alertTopic.topicArn,
    };
    const logging = (streamPrefix: string) => ecs.LogDrivers.awsLogs({ logGroup: this.logGroup, streamPrefix });
    const mount = (container: ecs.ContainerDefinition) =>
      container.addMountPoints({ sourceVolume: 'data', containerPath: DATA_MOUNT, readOnly: false });

    const restore = this.taskDefinition.addContainer(CONTAINERS.restore, {
      image: props.images.sidecar,
      command: ['restore'],
      essential: false,
      memoryReservationMiB: 128,
      memoryLimitMiB: 768,
      environment: sidecarEnv,
      logging: logging(CONTAINERS.restore),
    });
    mount(restore);

    const minecraft = this.taskDefinition.addContainer(CONTAINERS.minecraft, {
      image: props.images.minecraft,
      essential: true,
      memoryLimitMiB: size.containerMemoryMiB,
      memoryReservationMiB: size.containerMemoryMiB,
      stopTimeout: cdk.Duration.seconds(120),
      environment: minecraftEnvironment(size, props.game),
      secrets: {
        VERSION: ecs.Secret.fromSsmParameter(config.version.parameter),
        RCON_PASSWORD: ecs.Secret.fromSecretsManager(config.rconSecret),
      },
      portMappings: [{ containerPort: MINECRAFT_PORT, hostPort: MINECRAFT_PORT, protocol: ecs.Protocol.TCP }],
      healthCheck: {
        command: ['CMD', 'mc-health'],
        interval: cdk.Duration.seconds(30),
        timeout: cdk.Duration.seconds(10),
        retries: 3,
        startPeriod: cdk.Duration.seconds(300), // first boot downloads the jar and generates spawn
      },
      ulimits: [{ name: ecs.UlimitName.NOFILE, softLimit: 65536, hardLimit: 65536 }],
      logging: logging(CONTAINERS.minecraft),
    });
    mount(minecraft);
    minecraft.addContainerDependencies({ container: restore, condition: ecs.ContainerDependencyCondition.SUCCESS });

    const backup = this.taskDefinition.addContainer(CONTAINERS.backup, {
      image: props.images.sidecar,
      command: ['backup'],
      essential: false, // a backup bug must never take the game down; alarms cover backup failures
      memoryReservationMiB: 256,
      memoryLimitMiB: 768,
      stopTimeout: cdk.Duration.seconds(300), // final snapshot: kick, save-off, flush, archive, upload
      environment: sidecarEnv,
      secrets: { RCON_PASSWORD: ecs.Secret.fromSecretsManager(config.rconSecret) },
      logging: logging(CONTAINERS.backup),
    });
    mount(backup);
    cdk.Validations.of(this.taskDefinition.obtainExecutionRole()).acknowledge({
      id: 'AwsSolutions-IAM5',
      reason: 'ecr:GetAuthorizationToken only supports Resource *; other execution-role grants are CDK-scoped.',
    });
    backup.addContainerDependencies({ container: minecraft, condition: ecs.ContainerDependencyCondition.HEALTHY });

    this.service = new ecs.Ec2Service(this, 'Service', {
      serviceName: serviceNameFor(props.serverName),
      cluster: props.compute.cluster,
      taskDefinition: this.taskDefinition,
      desiredCount: 0,
      minHealthyPercent: 0, // never run two servers against one world (session.lock)
      maxHealthyPercent: 100,
      capacityProviderStrategies: [{ capacityProvider: props.compute.capacityProvider.capacityProviderName, weight: 1 }],
      enableExecuteCommand: true, // break-glass shell / rcon-cli via ECS Exec
      propagateTags: ecs.PropagatedTagSource.SERVICE,
      circuitBreaker: { enable: true, rollback: false },
    });
    // The capacity provider must be associated with the cluster before the service can use it.
    this.service.node.addDependency(props.compute.cluster);
  }
}

/** itzg/minecraft-server settings. Whitelist/ops come from files the restore container writes. */
export function minecraftEnvironment(size: SizePreset, game: GameSettings): Record<string, string> {
  return {
    EULA: 'TRUE',
    TYPE: 'VANILLA',
    MEMORY: size.heap,
    USE_AIKAR_FLAGS: 'true',
    ONLINE_MODE: 'TRUE',
    // whitelist.json / ops.json are rendered by `restore` from SSM (with UUIDs); itzg leaves them as-is
    // because WHITELIST/OPS env vars are not set.
    ENABLE_WHITELIST: 'TRUE',
    ENFORCE_WHITELIST: 'TRUE',
    ENABLE_RCON: 'true',
    RCON_PORT: `${RCON_PORT}`,
    BROADCAST_RCON_TO_OPS: 'false',
    HIDE_ONLINE_PLAYERS: 'true',
    DIFFICULTY: game.difficulty,
    MOTD: game.motd,
    MAX_PLAYERS: `${game.maxPlayers}`,
    LEVEL: 'world',
    STOP_DURATION: '100',
    ENABLE_AUTOSTOP: 'FALSE', // decision 7: no idle auto-stop
    ...Object.fromEntries(Object.entries(game.serverProperties).map(([k, v]) => [k.toUpperCase().replace(/-/g, '_'), v])),
  };
}

/** Environment shared by every mode of the Java sidecar image. */
export function sidecarEnvironment(
  scope: Construct,
  serverName: string,
  bucket: s3.IBucket,
  backups: { readonly intervalMinutes: number; readonly keepAuto: number },
): Record<string, string> {
  return {
    SERVER_NAME: serverName,
    BUCKET: bucket.bucketName,
    PARAM_PREFIX: paramPrefix(serverName),
    AWS_REGION: cdk.Stack.of(scope).region,
    DATA_DIR: DATA_MOUNT,
    RCON_HOST: '127.0.0.1',
    RCON_PORT: `${RCON_PORT}`,
    BACKUP_INTERVAL_MINUTES: `${backups.intervalMinutes}`,
    KEEP_AUTO: `${backups.keepAuto}`,
  };
}

/**
 * Read/write this server's worlds in S3, read its SSM settings, and update only the listed SSM parameters.
 */
export function grantWorldAccess(role: iam.IRole, serverName: string, bucket: s3.IBucket, writableParams: string[]): void {
  const stack = cdk.Stack.of(role);
  const root = worldPrefix(serverName);
  const prefix = paramPrefix(serverName);

  // Snapshots, WORLD.json, LATEST.json, _trash: this server's prefix only.
  role.addToPrincipalPolicy(new iam.PolicyStatement({
    actions: ['s3:GetObject', 's3:PutObject', 's3:DeleteObject', 's3:GetObjectTagging', 's3:PutObjectTagging',
      's3:AbortMultipartUpload', 's3:GetObjectAttributes'],
    resources: [bucket.arnForObjects(`${root}*`)],
  }));
  role.addToPrincipalPolicy(new iam.PolicyStatement({
    actions: ['s3:ListBucket'],
    resources: [bucket.bucketArn],
    conditions: { StringLike: { 's3:prefix': [`${root}*`] } },
  }));
  const paramArn = (name: string) => stack.formatArn({ service: 'ssm', resource: 'parameter', resourceName: `${prefix.slice(1)}/${name}` });
  role.addToPrincipalPolicy(new iam.PolicyStatement({
    actions: ['ssm:GetParameter', 'ssm:GetParameters', 'ssm:GetParametersByPath'],
    resources: [paramArn('*')],
  }));
  if (writableParams.length > 0) {
    role.addToPrincipalPolicy(new iam.PolicyStatement({
      actions: ['ssm:PutParameter'],
      resources: writableParams.map(paramArn),
    }));
  }
  cdk.Validations.of(role).acknowledge({
    id: 'AwsSolutions-IAM5',
    reason: 'Wildcards are limited to this server\'s S3 prefix and SSM path (and ECS Exec\'s ssmmessages on *).',
  });
}
