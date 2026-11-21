import * as cdk from 'aws-cdk-lib/core';
import * as autoscaling from 'aws-cdk-lib/aws-autoscaling';
import * as ec2 from 'aws-cdk-lib/aws-ec2';
import * as ecs from 'aws-cdk-lib/aws-ecs';
import * as iam from 'aws-cdk-lib/aws-iam';
import { Construct } from 'constructs';
import { SizePreset } from '../config/sizes';

/** Host directory bind-mounted into every container as /data (fresh on every instance). */
export const HOST_DATA_DIR = '/var/lib/minecraft';
/** UID/GID used by itzg/minecraft-server and the sidecar image. */
export const MINECRAFT_UID = 1000;
/** Backstop for container stop timeouts on this instance (the sidecar needs time for the final upload). */
export const AGENT_STOP_TIMEOUT = '300s';

export interface ComputeProps {
  readonly serverName: string;
  readonly vpc: ec2.IVpc;
  readonly securityGroup: ec2.ISecurityGroup;
  readonly elasticIp: ec2.CfnEIP;
  readonly size: SizePreset;
}

/**
 * ECS cluster backed by an Auto Scaling group of **zero or one** on-demand Graviton instance.
 *
 * - The capacity provider (managed scaling + managed termination protection) creates the instance
 *   when the service wants a task and removes it after the task has fully stopped, so the only
 *   control anyone needs is the service's desiredCount (design: "one knob").
 * - User data associates the Elastic IP **before** the ECS agent starts (ecs.service runs after
 *   cloud-init), so the task only ever runs on the fixed address. If that fails, the instance powers
 *   off and the ASG replaces it.
 */
export class Compute extends Construct {
  public readonly cluster: ecs.Cluster;
  public readonly autoScalingGroup: autoscaling.AutoScalingGroup;
  public readonly capacityProvider: ecs.AsgCapacityProvider;
  public readonly instanceRole: iam.Role;

  constructor(scope: Construct, id: string, props: ComputeProps) {
    super(scope, id);
    const stack = cdk.Stack.of(this);

    this.cluster = new ecs.Cluster(this, 'Cluster', {
      clusterName: clusterNameFor(props.serverName), // fixed name: containers refer to it (no CFN cycle)
      vpc: props.vpc,
      containerInsightsV2: ecs.ContainerInsights.DISABLED, // custom metrics + ECS service metrics are enough; saves cost
    });
    cdk.Validations.of(this.cluster).acknowledge({
      id: 'AwsSolutions-ECS4',
      reason: 'Container Insights costs more than the server; the dashboard uses ECS service metrics and sidecar metrics.',
    });

    this.instanceRole = new iam.Role(this, 'InstanceRole', {
      assumedBy: new iam.ServicePrincipal('ec2.amazonaws.com'),
      description: `Minecraft ${props.serverName} ECS container instance`,
    });
    // Associate only this server's EIP, and only with instances that carry this server's tag.
    this.instanceRole.addToPolicy(new iam.PolicyStatement({
      actions: ['ec2:AssociateAddress'],
      resources: [stack.formatArn({ service: 'ec2', resource: 'elastic-ip', resourceName: props.elasticIp.attrAllocationId })],
    }));
    this.instanceRole.addToPolicy(new iam.PolicyStatement({
      actions: ['ec2:AssociateAddress'],
      resources: [stack.formatArn({ service: 'ec2', resource: 'instance', resourceName: '*' })],
      conditions: { StringEquals: { 'aws:ResourceTag/minecraft:server': props.serverName } },
    }));

    const userData = ec2.UserData.forLinux();
    userData.addCommands(...bootScript(props.elasticIp.attrAllocationId, stack.region));

    // Explicit launch template: never fall back to (deprecated) launch configurations,
    // regardless of the consuming app's feature flags.
    const launchTemplate = new ec2.LaunchTemplate(this, 'LaunchTemplate', {
      instanceType: new ec2.InstanceType(props.size.instanceType),
      machineImage: ecs.EcsOptimizedImage.amazonLinux2023(ecs.AmiHardwareType.ARM),
      securityGroup: props.securityGroup,
      associatePublicIpAddress: true, // needed to reach AWS APIs before the EIP is attached
      role: this.instanceRole,
      userData,
      requireImdsv2: true,
      blockDevices: [{
        deviceName: '/dev/xvda',
        volume: ec2.BlockDeviceVolume.ebs(30, {
          volumeType: ec2.EbsDeviceVolumeType.GP3,
          encrypted: true,
          deleteOnTermination: true,
        }),
      }],
    });

    this.autoScalingGroup = new autoscaling.AutoScalingGroup(this, 'Asg', {
      vpc: props.vpc,
      vpcSubnets: { subnetType: ec2.SubnetType.PUBLIC },
      launchTemplate,
      minCapacity: 0,
      maxCapacity: 1,
      // Free 1-minute metric for the health dashboard ("is the server machine running?").
      groupMetrics: [new autoscaling.GroupMetrics(autoscaling.GroupMetric.IN_SERVICE_INSTANCES)],
    });
    cdk.Tags.of(this.autoScalingGroup).add('Name', `minecraft-${props.serverName}`);
    cdk.Validations.of(this.autoScalingGroup).acknowledge({
      id: 'AwsSolutions-AS3',
      reason: 'Scaling activity is driven by the ECS capacity provider and surfaced on the health dashboard.',
    });
    cdk.Validations.of(this.autoScalingGroup).acknowledge({
      id: 'AwsSolutions-EC26',
      reason: 'The root volume is encrypted via the launch template block device mapping.',
    });

    this.capacityProvider = new ecs.AsgCapacityProvider(this, 'CapacityProvider', {
      autoScalingGroup: this.autoScalingGroup,
      enableManagedScaling: true,
      enableManagedTerminationProtection: true,
      targetCapacityPercent: 100,
      instanceWarmupPeriod: 120,
    });
    this.cluster.addAsgCapacityProvider(this.capacityProvider);

    cdk.Validations.of(this.instanceRole).acknowledge({
      id: 'AwsSolutions-IAM5',
      reason: 'ECS agent actions added by CDK for the capacity provider (ecs:Submit*, Resource *); '
        + 'AssociateAddress on instance/* is constrained by the minecraft:server tag condition.',
    });
  }
}

/** Deterministic ECS names, so task definitions can reference them without a dependency cycle. */
export function clusterNameFor(serverName: string): string {
  return `minecraft-${serverName}`;
}

export function serviceNameFor(serverName: string): string {
  return `minecraft-${serverName}`;
}

/** Boot script: data dir, ECS agent settings, then attach the Elastic IP (with retries). */
export function bootScript(allocationId: string, region: string): string[] {
  return [
    'set -euo pipefail',
    `mkdir -p ${HOST_DATA_DIR} && chown ${MINECRAFT_UID}:${MINECRAFT_UID} ${HOST_DATA_DIR}`,
    `echo "ECS_CONTAINER_STOP_TIMEOUT=${AGENT_STOP_TIMEOUT}" >> /etc/ecs/ecs.config`,
    'echo "ECS_ENABLE_TASK_IAM_ROLE_NETWORK_HOST=true" >> /etc/ecs/ecs.config',
    'command -v aws >/dev/null || dnf install -y -q awscli-2',
    'TOKEN=$(curl -sf -X PUT http://169.254.169.254/latest/api/token -H "X-aws-ec2-metadata-token-ttl-seconds: 300")',
    'IID=$(curl -sf -H "X-aws-ec2-metadata-token: $TOKEN" http://169.254.169.254/latest/meta-data/instance-id)',
    'EIP_ATTACHED=false',
    'for i in $(seq 1 10); do',
    `  if aws ec2 associate-address --region ${region} --allocation-id ${allocationId} --instance-id "$IID" --allow-reassociation; then`,
    '    EIP_ATTACHED=true; break',
    '  fi',
    '  sleep $((i * 3))',
    'done',
    // No `exit` here: CDK appends the ECS cluster settings after these commands.
    'if [ "$EIP_ATTACHED" != true ]; then',
    '  echo "Could not attach Elastic IP; powering off so the ASG replaces this instance" >&2',
    '  systemctl poweroff',
    'fi',
  ];
}
