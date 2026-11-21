import * as cdk from 'aws-cdk-lib/core';
import * as ec2 from 'aws-cdk-lib/aws-ec2';
import * as ecs from 'aws-cdk-lib/aws-ecs';
import * as events from 'aws-cdk-lib/aws-events';
import * as eventTargets from 'aws-cdk-lib/aws-events-targets';
import * as iam from 'aws-cdk-lib/aws-iam';
import * as lambda from 'aws-cdk-lib/aws-lambda';
import * as logs from 'aws-cdk-lib/aws-logs';
import * as scheduler from 'aws-cdk-lib/aws-scheduler';
import * as schedulerTargets from 'aws-cdk-lib/aws-scheduler-targets';
import * as sns from 'aws-cdk-lib/aws-sns';
import * as triggers from 'aws-cdk-lib/triggers';
import { Construct } from 'constructs';
import { javaLambdaCode } from './java-lambda-code';
import { SeededParameter } from './runtime-config';
import { Updater } from './updater';

export const RECONCILER_HANDLER = 'com.minecraftaws.lambdas.schedule.ScheduleReconcilerHandler::handleRequest';

export interface SchedulingProps {
  readonly serverName: string;
  readonly vpc: ec2.IVpc;
  readonly cluster: ecs.ICluster;
  readonly service: ecs.IBaseService;
  readonly updater: Updater;
  readonly scheduleParameter: SeededParameter;
  readonly alertTopic: sns.ITopic;
  /** false when versionPolicy is 'pinned': no pre-open update runs. */
  readonly includeUpdates: boolean;
}

/**
 * Turns the human-readable schedule (SSM) into EventBridge Scheduler one-time schedules.
 *
 * - **Reconciler Lambda** (Java 25): validates the YAML and syncs the `minecraft-<server>` schedule group
 *   with concrete update / start / stop actions for the next 21 days. It runs when the parameter changes,
 *   nightly at 03:30 ET (rolling the horizon forward), and once on deploy.
 * - **Start/stop schedules** call ECS UpdateService directly (universal target), so there is no Lambda in the
 *   start/stop path. **Update schedules** run the Fargate updater task.
 * - Invalid YAML leaves the existing schedules untouched and emails the operator what to fix.
 */
export class Scheduling extends Construct {
  public readonly group: scheduler.ScheduleGroup;
  public readonly reconciler: lambda.Function;
  public readonly schedulerRole: iam.Role;

  constructor(scope: Construct, id: string, props: SchedulingProps) {
    super(scope, id);
    const stack = cdk.Stack.of(this);
    const groupName = `minecraft-${props.serverName}`;

    this.group = new scheduler.ScheduleGroup(this, 'Group', {
      scheduleGroupName: groupName,
      removalPolicy: cdk.RemovalPolicy.DESTROY,
    });

    // Role EventBridge Scheduler assumes for the schedules the reconciler creates.
    this.schedulerRole = new iam.Role(this, 'SchedulerRole', {
      assumedBy: new iam.ServicePrincipal('scheduler.amazonaws.com', {
        conditions: { StringEquals: { 'aws:SourceAccount': stack.account } },
      }),
      description: `Minecraft ${props.serverName}: scheduled start/stop/update`,
    });
    this.schedulerRole.addToPolicy(new iam.PolicyStatement({
      actions: ['ecs:UpdateService'],
      resources: [props.service.serviceArn],
    }));
    const updaterTd = props.updater.taskDefinition;
    this.schedulerRole.addToPolicy(new iam.PolicyStatement({
      actions: ['ecs:RunTask'],
      resources: [stack.formatArn({ service: 'ecs', resource: 'task-definition', resourceName: `${updaterTd.family}:*` })],
      conditions: { ArnEquals: { 'ecs:cluster': props.cluster.clusterArn } },
    }));
    this.schedulerRole.addToPolicy(new iam.PolicyStatement({
      actions: ['iam:PassRole'],
      resources: [updaterTd.taskRole.roleArn, updaterTd.obtainExecutionRole().roleArn],
    }));
    this.schedulerRole.addToPolicy(new iam.PolicyStatement({
      actions: ['ecs:TagResource'], // RunTask with propagated tags
      resources: ['*'],
      conditions: { StringEquals: { 'ecs:CreateAction': 'RunTask' } },
    }));

    this.reconciler = new lambda.Function(this, 'Reconciler', {
      description: `Minecraft ${props.serverName}: sync the schedule (SSM) into EventBridge Scheduler`,
      runtime: lambda.Runtime.JAVA_25,
      architecture: lambda.Architecture.ARM_64,
      handler: RECONCILER_HANDLER,
      code: javaLambdaCode(),
      memorySize: 1024,
      timeout: cdk.Duration.minutes(2),
      reservedConcurrentExecutions: 1, // serialize reconciles: the diff is not safe to run concurrently
      logGroup: new logs.LogGroup(this, 'ReconcilerLogs', {
        retention: logs.RetentionDays.ONE_MONTH,
        removalPolicy: cdk.RemovalPolicy.DESTROY,
      }),
      environment: {
        SCHEDULE_GROUP: groupName,
        SCHEDULE_PARAMETER: props.scheduleParameter.parameterName,
        CLUSTER_ARN: props.cluster.clusterArn,
        SERVICE_NAME: props.service.serviceName,
        SCHEDULER_ROLE_ARN: this.schedulerRole.roleArn,
        UPDATER_TASK_DEFINITION_ARN: updaterTd.taskDefinitionArn,
        UPDATER_SUBNETS: props.vpc.publicSubnets.map((s) => s.subnetId).join(','),
        UPDATER_SECURITY_GROUP: props.updater.securityGroup.securityGroupId,
        INCLUDE_UPDATES: `${props.includeUpdates}`,
        ALERT_TOPIC_ARN: props.alertTopic.topicArn,
        JAVA_TOOL_OPTIONS: '-XX:+TieredCompilation -XX:TieredStopAtLevel=1', // faster cold start
      },
    });
    this.reconciler.node.addDependency(props.scheduleParameter.seed);
    cdk.Validations.of(this.reconciler).acknowledge({
      id: 'Annotation::@aws-cdk/aws-lambda:addPermissionsToVersionOrAlias',
      reason: 'Invoked unqualified only (events rule, scheduler, trigger, mc CLI); no versions or aliases are used.',
    });
    this.reconciler.addToRolePolicy(new iam.PolicyStatement({
      actions: ['ssm:GetParameter'],
      resources: [stack.formatArn({ service: 'ssm', resource: 'parameter', resourceName: props.scheduleParameter.parameterName.slice(1) })],
    }));
    this.reconciler.addToRolePolicy(new iam.PolicyStatement({
      actions: ['scheduler:ListSchedules'],
      resources: ['*'], // ListSchedules does not support resource-level permissions
    }));
    this.reconciler.addToRolePolicy(new iam.PolicyStatement({
      actions: ['scheduler:CreateSchedule', 'scheduler:DeleteSchedule', 'scheduler:GetSchedule'],
      resources: [stack.formatArn({ service: 'scheduler', resource: 'schedule', resourceName: `${groupName}/*` })],
    }));
    this.reconciler.addToRolePolicy(new iam.PolicyStatement({
      actions: ['iam:PassRole'],
      resources: [this.schedulerRole.roleArn],
      conditions: { StringEquals: { 'iam:PassedToService': 'scheduler.amazonaws.com' } },
    }));
    props.alertTopic.grantPublish(this.reconciler);

    // 1) Operator edits the schedule parameter.
    new events.Rule(this, 'OnScheduleChange', {
      description: `Minecraft ${props.serverName}: re-plan when the schedule changes`,
      eventPattern: {
        source: ['aws.ssm'],
        detailType: ['Parameter Store Change'],
        detail: { name: [props.scheduleParameter.parameterName], operation: ['Create', 'Update'] },
      },
      targets: [new eventTargets.LambdaFunction(this.reconciler, { retryAttempts: 2 })],
    });

    // 2) Nightly top-up of the 21-day horizon (default group: the reconciler owns its own group).
    const nightlyRole = new iam.Role(this, 'NightlyRole', {
      assumedBy: new iam.ServicePrincipal('scheduler.amazonaws.com', {
        conditions: { StringEquals: { 'aws:SourceAccount': stack.account } },
      }),
      description: `Minecraft ${props.serverName}: nightly schedule reconcile`,
    });
    new scheduler.Schedule(this, 'Nightly', {
      description: `Minecraft ${props.serverName}: extend the schedule horizon`,
      schedule: scheduler.ScheduleExpression.cron({ minute: '30', hour: '3', timeZone: cdk.TimeZone.AMERICA_NEW_YORK }),
      target: new schedulerTargets.LambdaInvoke(this.reconciler, {
        input: scheduler.ScheduleTargetInput.fromObject({ source: 'nightly' }),
        retryAttempts: 3,
        role: nightlyRole,
      }),
    });

    // 3) Once per deploy that changes the function (including the first).
    const onDeploy = new triggers.Trigger(this, 'OnDeploy', {
      handler: this.reconciler,
      executeOnHandlerChange: true,
      timeout: cdk.Duration.minutes(3),
    });
    onDeploy.executeAfter(this.group, props.service, props.scheduleParameter.seed, this.schedulerRole);

    acknowledgeNag(this);
  }
}

function acknowledgeNag(scope: Scheduling): void {
  const v = cdk.Validations.of(scope);
  v.acknowledge({
    id: 'AwsSolutions-IAM4',
    reason: 'AWSLambdaBasicExecutionRole on the reconciler and the CDK trigger provider grants only CloudWatch Logs writes.',
  });
  v.acknowledge({
    id: 'AwsSolutions-IAM5',
    reason: 'scheduler:ListSchedules and ecs:TagResource (RunTask-scoped) require Resource *; other wildcards are '
      + 'limited to this server\'s schedule group, updater task family and the reconciler\'s own versions (<arn>:*).',
  });
  v.acknowledge({
    id: 'AwsSolutions-L1',
    reason: 'Java 25 is the newest Lambda Java runtime; the CDK trigger provider runtime is managed by aws-cdk-lib.',
  });
}
