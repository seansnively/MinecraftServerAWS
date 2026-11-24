import * as fs from 'node:fs';
import * as cdk from 'aws-cdk-lib/core';
import { Construct } from 'constructs';
import { parse as parseYaml } from 'yaml';
import { resolveSize, ServerSize, SizePreset } from './config/sizes';
import { Alerts } from './constructs/alerts';
import { Compute } from './constructs/compute';
import { Control } from './constructs/control';
import { Images } from './constructs/images';
import { Monitoring } from './constructs/monitoring';
import { MINECRAFT_PORT, Network } from './constructs/network';
import { RuntimeConfig } from './constructs/runtime-config';
import { Scheduling } from './constructs/scheduling';
import { ServerService } from './constructs/server-service';
import { Storage } from './constructs/storage';
import { Updater } from './constructs/updater';

/** Pinned itzg/minecraft-server build (mirrored into our ECR at deploy time). */
export const DEFAULT_ITZG_IMAGE_TAG = '2026.11.0-java25';
/** Version the world starts on; the updater moves it afterwards via SSM. */
export const DEFAULT_INITIAL_VERSION = '26.3';

/** Used when no schedule file is given: server only runs when started manually. */
export const EMPTY_SCHEDULE_YAML = 'timezone: America/New_York\nstart_early_minutes: 10\nweekly: {}\none_off: []\nskip: []\n';

export type VersionPolicy = 'auto' | 'notify' | 'pinned';
export type Difficulty = 'peaceful' | 'easy' | 'normal' | 'hard';

export interface MinecraftSettings {
  /** itzg/minecraft-server image tag. @default DEFAULT_ITZG_IMAGE_TAG */
  readonly imageTag?: string;
  /** Minecraft version used to seed SSM on first deploy. @default DEFAULT_INITIAL_VERSION */
  readonly initialVersion?: string;
  /** How new releases are handled before scheduled opens. @default 'auto' */
  readonly versionPolicy?: VersionPolicy;
  readonly difficulty?: Difficulty;
  readonly motd?: string;
  readonly maxPlayers?: number;
  /** Extra server.properties values passed through to the image. */
  readonly serverProperties?: Record<string, string>;
}

export interface PlayerSettings {
  /** Java Edition usernames allowed to join (seeds SSM; resolved to UUIDs). */
  readonly allow: string[];
  /** Subset of `allow` that get operator permissions. */
  readonly ops?: string[];
}

export interface BackupSettings {
  /** @default 15 */
  readonly intervalMinutes?: number;
  /** Number of `auto/` snapshots kept. @default 4 */
  readonly keepAuto?: number;
  /** @default 60 */
  readonly keepShutdownDays?: number;
  /** @default 60 */
  readonly keepPreUpdateDays?: number;
}

export interface AlertSettings {
  readonly email?: string;
  /** @default 15 */
  readonly monthlyBudgetUsd?: number;
}

export interface MinecraftServerProps {
  /** Lowercase name used in resource names, SSM paths and S3 prefixes. */
  readonly serverName: string;
  /** @default 'medium' */
  readonly size?: ServerSize;
  /** Optional ARM instance type overriding the preset. */
  readonly instanceType?: string;
  readonly minecraft?: MinecraftSettings;
  readonly players: PlayerSettings;
  /** Path to the seed schedule YAML (copied into SSM on first deploy only). */
  readonly scheduleFile?: string;
  readonly backups?: BackupSettings;
  readonly alerts?: AlertSettings;
  /** Create the Health and Costs dashboards. @default true */
  readonly dashboards?: boolean;
}

/**
 * A scheduled, allow-listed, auto-updating vanilla Minecraft Java server on ECS (EC2, ARM),
 * with a fixed Elastic IP and S3 world snapshots.
 *
 * Built incrementally in Phase 3 (see claude/notes/design.md): network, storage, runtime config,
 * images, compute, the ECS service, alerts, the updater, scheduling and monitoring are in place.
 */
export class MinecraftServer extends Construct {
  public readonly serverName: string;
  public readonly size: SizePreset;
  public readonly backups: Required<BackupSettings>;
  public readonly minecraft: Required<Pick<MinecraftSettings, 'imageTag' | 'initialVersion' | 'versionPolicy'>>;
  public readonly network: Network;
  public readonly storage: Storage;
  public readonly config: RuntimeConfig;
  public readonly images: Images;
  public readonly compute: Compute;
  public readonly server: ServerService;
  public readonly alerts: Alerts;
  public readonly updater: Updater;
  public readonly scheduling: Scheduling;
  public readonly monitoring?: Monitoring;
  public readonly control: Control;

  constructor(scope: Construct, id: string, props: MinecraftServerProps) {
    super(scope, id);
    validateProps(props);

    this.serverName = props.serverName;
    this.size = resolveSize(props.size, { instanceType: props.instanceType });
    this.backups = {
      intervalMinutes: props.backups?.intervalMinutes ?? 15,
      keepAuto: props.backups?.keepAuto ?? 4,
      keepShutdownDays: props.backups?.keepShutdownDays ?? 60,
      keepPreUpdateDays: props.backups?.keepPreUpdateDays ?? 60,
    };
    this.minecraft = {
      imageTag: props.minecraft?.imageTag ?? DEFAULT_ITZG_IMAGE_TAG,
      initialVersion: props.minecraft?.initialVersion ?? DEFAULT_INITIAL_VERSION,
      versionPolicy: props.minecraft?.versionPolicy ?? 'auto',
    };

    this.network = new Network(this, 'Network', { serverName: props.serverName });
    this.storage = new Storage(this, 'Storage', {
      serverName: props.serverName,
      keepShutdownDays: this.backups.keepShutdownDays,
      keepPreUpdateDays: this.backups.keepPreUpdateDays,
    });
    this.config = new RuntimeConfig(this, 'Config', {
      serverName: props.serverName,
      scheduleYaml: readScheduleYaml(props.scheduleFile),
      players: props.players.allow,
      ops: props.players.ops ?? [],
      initialVersion: this.minecraft.initialVersion,
    });

    this.images = new Images(this, 'Images', { itzgTag: this.minecraft.imageTag });
    this.compute = new Compute(this, 'Compute', {
      serverName: props.serverName,
      vpc: this.network.vpc,
      securityGroup: this.network.securityGroup,
      elasticIp: this.network.elasticIp,
      size: this.size,
    });
    this.alerts = new Alerts(this, 'Alerts', { serverName: props.serverName, email: props.alerts?.email });
    this.server = new ServerService(this, 'Server', {
      serverName: props.serverName,
      compute: this.compute,
      images: this.images,
      bucket: this.storage.bucket,
      config: this.config,
      size: this.size,
      game: {
        difficulty: props.minecraft?.difficulty ?? 'normal',
        motd: props.minecraft?.motd ?? 'A Minecraft Server',
        maxPlayers: props.minecraft?.maxPlayers ?? 10,
        serverProperties: props.minecraft?.serverProperties ?? {},
      },
      backups: this.backups,
      alertTopic: this.alerts.topic,
    });

    this.updater = new Updater(this, 'Updater', {
      serverName: props.serverName,
      vpc: this.network.vpc,
      images: this.images,
      bucket: this.storage.bucket,
      alertTopic: this.alerts.topic,
      logGroup: this.server.logGroup,
      versionPolicy: this.minecraft.versionPolicy,
      backups: this.backups,
    });
    this.scheduling = new Scheduling(this, 'Scheduling', {
      serverName: props.serverName,
      vpc: this.network.vpc,
      cluster: this.compute.cluster,
      service: this.server.service,
      updater: this.updater,
      scheduleParameter: this.config.schedule,
      alertTopic: this.alerts.topic,
      includeUpdates: this.minecraft.versionPolicy !== 'pinned',
    });

    this.control = new Control(this, 'Control', {
      serverName: props.serverName,
      stackName: cdk.Stack.of(this).stackName,
      bucket: this.storage.bucket,
      logGroup: this.server.logGroup,
      reconciler: this.scheduling.reconciler,
      updater: this.updater,
      allowedIps: this.network.allowedIps,
    });
    this.output('AllowedIpsListId', { description: 'Managed prefix list edited by `mc ips`', value: this.network.allowedIps.prefixListId });
    this.output('OperatorPolicyArn', {
      description: 'Attach to the IAM user/role of whoever runs the server day to day',
      value: this.control.operatorPolicy.managedPolicyArn,
    });
    this.output('ConsoleStartStop', {
      description: 'Systems Manager > Automation > Execute automation > these runbooks',
      value: `Minecraft-${props.serverName}-Start / Minecraft-${props.serverName}-Stop`,
    });

    const serverAddress = cdk.Fn.join(':', [this.network.elasticIp.attrPublicIp, `${MINECRAFT_PORT}`]);
    if (props.dashboards ?? true) {
      this.monitoring = new Monitoring(this, 'Monitoring', {
        serverName: props.serverName,
        alertTopic: this.alerts.topic,
        cluster: this.compute.cluster,
        service: this.server.service,
        autoScalingGroup: this.compute.autoScalingGroup,
        logGroup: this.server.logGroup,
        reconciler: this.scheduling.reconciler,
        bucket: this.storage.bucket,
        serverAddress,
        monthlyBudgetUsd: props.alerts?.monthlyBudgetUsd ?? 15,
        budgetEmail: props.alerts?.email,
      });
      const dashboardUrl = (name: string) =>
        `https://us-east-1.console.aws.amazon.com/cloudwatch/home?region=us-east-1#dashboards/dashboard/${name}`;
      this.output('HealthDashboardUrl', { value: dashboardUrl(`Minecraft-${props.serverName}-Health`) });
      this.output('CostsDashboardUrl', { value: dashboardUrl(`Minecraft-${props.serverName}-Costs`) });
    }

    this.output('ServerAddress', {
      description: 'Address players add in Minecraft (Multiplayer > Add Server)',
      value: serverAddress,
    });
    this.output('BackupBucketName', { value: this.storage.bucket.bucketName });
    this.output('ClusterName', { value: this.compute.cluster.clusterName });
    this.output('ServiceName', { value: this.server.service.serviceName });
    this.output('LogGroupName', { value: this.server.logGroup.logGroupName });
    this.output('ScheduleFunctionName', {
      description: 'Lambda used by `mc schedule check` to validate a schedule',
      value: this.scheduling.reconciler.functionName,
    });
    this.output('UpdaterTaskDefinitionArn', { value: this.updater.taskDefinition.taskDefinitionArn });
    this.output('UpdaterSecurityGroupId', { value: this.updater.securityGroup.securityGroupId });
    this.output('PublicSubnetIds', { value: this.network.vpc.publicSubnets.map((s) => s.subnetId).join(',') });
    this.output('AlertTopicArn', { value: this.alerts.topic.topicArn });

    cdk.Tags.of(this).add('project', 'minecraft-server');
    cdk.Tags.of(this).add('minecraft:server', props.serverName);
  }

  /**
   * Stack output with a fixed logical id (e.g. `ServerAddress`), so the operator scripts can read it
   * with `describe-stacks` without knowing construct paths. One MinecraftServer per stack.
   */
  private output(id: string, props: cdk.CfnOutputProps): cdk.CfnOutput {
    const out = new cdk.CfnOutput(this, id, props);
    out.overrideLogicalId(id);
    return out;
  }
}

/**
 * Reads the seed schedule. Full validation happens in the Java reconciler (the single schedule
 * parser); here we only catch files that aren't YAML or are in the wrong timezone.
 */
function readScheduleYaml(file?: string): string {
  if (!file) {
    return EMPTY_SCHEDULE_YAML;
  }
  const text = fs.readFileSync(file, 'utf8');
  const doc = parseYaml(text) as { timezone?: unknown } | null;
  if (!doc || typeof doc !== 'object' || doc.timezone !== 'America/New_York') {
    throw new Error(`${file}: must be a YAML mapping with 'timezone: America/New_York'.`);
  }
  return text;
}

function validateProps(props: MinecraftServerProps): void {
  if (!/^[a-z][a-z0-9-]{1,30}[a-z0-9]$/.test(props.serverName)) {
    throw new Error(`serverName '${props.serverName}' must be 3-32 lowercase letters, digits or hyphens.`);
  }
  const b = props.backups ?? {};
  if (b.intervalMinutes !== undefined && (b.intervalMinutes < 5 || b.intervalMinutes > 60)) {
    throw new Error('backups.intervalMinutes must be between 5 and 60.');
  }
  if (b.keepAuto !== undefined && b.keepAuto < 1) {
    throw new Error('backups.keepAuto must be at least 1.');
  }
  const allow = new Set(props.players.allow.map((p) => p.toLowerCase()));
  for (const op of props.players.ops ?? []) {
    if (!allow.has(op.toLowerCase())) {
      throw new Error(`op '${op}' must also be in players.allow.`);
    }
  }
}
