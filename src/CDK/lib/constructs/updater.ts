import * as cdk from 'aws-cdk-lib/core';
import * as ec2 from 'aws-cdk-lib/aws-ec2';
import * as ecs from 'aws-cdk-lib/aws-ecs';
import * as iam from 'aws-cdk-lib/aws-iam';
import * as logs from 'aws-cdk-lib/aws-logs';
import * as s3 from 'aws-cdk-lib/aws-s3';
import * as sns from 'aws-cdk-lib/aws-sns';
import { Construct } from 'constructs';
import { Images } from './images';
import { grantWorldAccess, sidecarEnvironment } from './server-service';

/** Highest Java major version the pinned itzg image runs; newer Minecraft releases are skipped with an alert. */
export const IMAGE_JAVA_VERSION = 25;

export interface UpdaterProps {
  readonly serverName: string;
  readonly vpc: ec2.IVpc;
  readonly images: Images;
  readonly bucket: s3.IBucket;
  readonly alertTopic: sns.ITopic;
  readonly logGroup: logs.ILogGroup;
  readonly versionPolicy: 'auto' | 'notify' | 'pinned';
  readonly backups: { readonly intervalMinutes: number; readonly keepAuto: number };
}

/**
 * Pre-open update check, run as a short Fargate task (sidecar image, `update` mode) ~20 minutes before
 * each scheduled opening, and on demand by `mc start --update`:
 *
 *   Mojang manifest → newer release? → Java requirement ≤ 25? → active world not on hold?
 *   → copy the world's latest snapshot to pre-update/ → bump /minecraft/<server>/version → alert.
 *
 * Fargate (not the EC2 instance) so the check can run while the server is off; it needs no Elastic IP.
 */
export class Updater extends Construct {
  public readonly taskDefinition: ecs.FargateTaskDefinition;
  public readonly securityGroup: ec2.SecurityGroup;

  constructor(scope: Construct, id: string, props: UpdaterProps) {
    super(scope, id);

    this.securityGroup = new ec2.SecurityGroup(this, 'SecurityGroup', {
      vpc: props.vpc,
      description: `Minecraft ${props.serverName} updater: outbound only (Mojang, S3, SSM, SNS)`,
      allowAllOutbound: true,
    });

    this.taskDefinition = new ecs.FargateTaskDefinition(this, 'Task', {
      cpu: 256,
      memoryLimitMiB: 512,
      runtimePlatform: { cpuArchitecture: ecs.CpuArchitecture.ARM64, operatingSystemFamily: ecs.OperatingSystemFamily.LINUX },
    });
    this.taskDefinition.addContainer('update', {
      image: props.images.sidecar,
      command: ['update'],
      essential: true,
      environment: {
        ...sidecarEnvironment(this, props.serverName, props.bucket, props.backups),
        VERSION_POLICY: props.versionPolicy,
        IMAGE_JAVA_VERSION: `${IMAGE_JAVA_VERSION}`,
        ALERT_TOPIC_ARN: props.alertTopic.topicArn,
      },
      logging: ecs.LogDrivers.awsLogs({ logGroup: props.logGroup, streamPrefix: 'update' }),
    });
    cdk.Validations.of(this.taskDefinition).acknowledge({
      id: 'AwsSolutions-ECS2',
      reason: 'Environment variables hold non-secret configuration only.',
    });

    const taskRole = this.taskDefinition.taskRole as iam.Role;
    grantWorldAccess(taskRole, props.serverName, props.bucket, ['version']);
    props.alertTopic.grantPublish(taskRole);
    cdk.Validations.of(this.taskDefinition.obtainExecutionRole()).acknowledge({
      id: 'AwsSolutions-IAM5',
      reason: 'ecr:GetAuthorizationToken only supports Resource *; other execution-role grants are CDK-scoped.',
    });
  }
}
