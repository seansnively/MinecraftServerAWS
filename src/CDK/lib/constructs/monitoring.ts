import * as cdk from 'aws-cdk-lib/core';
import * as autoscaling from 'aws-cdk-lib/aws-autoscaling';
import * as budgets from 'aws-cdk-lib/aws-budgets';
import * as cw from 'aws-cdk-lib/aws-cloudwatch';
import * as cwActions from 'aws-cdk-lib/aws-cloudwatch-actions';
import * as ecs from 'aws-cdk-lib/aws-ecs';
import * as events from 'aws-cdk-lib/aws-events';
import * as eventTargets from 'aws-cdk-lib/aws-events-targets';
import * as iam from 'aws-cdk-lib/aws-iam';
import * as lambda from 'aws-cdk-lib/aws-lambda';
import * as logs from 'aws-cdk-lib/aws-logs';
import * as s3 from 'aws-cdk-lib/aws-s3';
import * as sns from 'aws-cdk-lib/aws-sns';
import { Construct } from 'constructs';
import { clusterNameFor, serviceNameFor } from './compute';

/** Namespace/dimension of the sidecar's EMF metrics (see the Java `Metrics` class). */
export const METRIC_NAMESPACE = 'Minecraft';

/** Alarm thresholds (exported for tests and docs). */
export const THRESHOLDS = {
  /** Backup older than this while the server runs → alarm (interval is 15 min). */
  backupAgeSeconds: 30 * 60,
  /** Average tick time above this means the server can't keep up (20 ticks/s = 50 ms). */
  tickMs: 50,
  /** Running this long continuously → reminder email (no auto-stop, decision 7). */
  longRunningHours: 8,
} as const;

export interface MonitoringProps {
  readonly serverName: string;
  readonly alertTopic: sns.ITopic;
  readonly cluster: ecs.ICluster;
  readonly service: ecs.Ec2Service;
  readonly autoScalingGroup: autoscaling.AutoScalingGroup;
  readonly logGroup: logs.ILogGroup;
  readonly reconciler: lambda.IFunction;
  readonly bucket: s3.IBucket;
  readonly serverAddress: string;
  readonly monthlyBudgetUsd: number;
  /** Budget emails go here directly (they also go to the alert topic). */
  readonly budgetEmail?: string;
}

/**
 * Two CloudWatch dashboards (Health, Costs), alarms that email the operator via the alert topic, a crash
 * notification for the server task, and an AWS Budget.
 *
 * Metrics come from: the sidecar (EMF, namespace `Minecraft`), ECS service CPU/memory, the ASG
 * (group metrics), EventBridge Scheduler, the reconciler Lambda, S3 storage metrics and AWS/Billing.
 * No Container Insights (cost), no Cost Explorer widget (billing metrics + the budget cover it).
 */
export class Monitoring extends Construct {
  public readonly healthDashboard: cw.Dashboard;
  public readonly costsDashboard: cw.Dashboard;
  public readonly alarms: cw.Alarm[] = [];

  constructor(scope: Construct, id: string, props: MonitoringProps) {
    super(scope, id);
    const server = props.serverName;
    const action = new cwActions.SnsAction(props.alertTopic);
    const mc = (metricName: string, statistic: string, period = cdk.Duration.minutes(1), label?: string) =>
      new cw.Metric({ namespace: METRIC_NAMESPACE, metricName, dimensionsMap: { Server: server }, statistic, period, label });

    // ------------------------------------------------------------------------------------------ metrics
    const players = mc('PlayersOnline', 'Maximum', undefined, 'Players online');
    const tick = mc('TickTimeMs', 'Average', cdk.Duration.minutes(5), 'Avg tick time (ms)');
    const backupAge = mc('LastBackupAgeSeconds', 'Maximum', cdk.Duration.minutes(5), 'Minutes since last backup');
    const backupOk = mc('BackupSuccess', 'Sum', cdk.Duration.minutes(15), 'Backups OK');
    const backupFail = mc('BackupFailure', 'Sum', cdk.Duration.minutes(15), 'Backups failed');
    const serverUp = mc('ServerUp', 'Sum', cdk.Duration.hours(1), 'Minutes up');
    const svcDims = { ClusterName: clusterNameFor(server), ServiceName: serviceNameFor(server) };
    const cpu = new cw.Metric({ namespace: 'AWS/ECS', metricName: 'CPUUtilization', dimensionsMap: svcDims, statistic: 'Average', label: 'CPU %' });
    const mem = new cw.Metric({ namespace: 'AWS/ECS', metricName: 'MemoryUtilization', dimensionsMap: svcDims, statistic: 'Average', label: 'Memory %' });
    const instances = new cw.Metric({
      namespace: 'AWS/AutoScaling', metricName: 'GroupInServiceInstances',
      dimensionsMap: { AutoScalingGroupName: props.autoScalingGroup.autoScalingGroupName },
      statistic: 'Maximum', period: cdk.Duration.minutes(1), label: 'Server machine running',
    });
    const schedulerErrors = new cw.Metric({ namespace: 'AWS/Scheduler', metricName: 'TargetErrorCount', statistic: 'Sum', period: cdk.Duration.minutes(5), label: 'Schedule target errors' });
    const schedulerDropped = new cw.Metric({ namespace: 'AWS/Scheduler', metricName: 'InvocationDroppedCount', statistic: 'Sum', period: cdk.Duration.minutes(5), label: 'Schedules dropped' });
    const schedulerAttempts = new cw.Metric({ namespace: 'AWS/Scheduler', metricName: 'InvocationAttemptCount', statistic: 'Sum', period: cdk.Duration.hours(1), label: 'Schedules fired' });
    const reconcilerErrors = props.reconciler.metricErrors({ period: cdk.Duration.minutes(5), statistic: 'Sum', label: 'Reconciler errors' });

    // ------------------------------------------------------------------------------------------- alarms
    const alarm = (aid: string, a: cw.AlarmProps) => {
      const created = new cw.Alarm(this, aid, { ...a, alarmName: `minecraft-${server}-${a.alarmName}` });
      created.addAlarmAction(action);
      this.alarms.push(created);
      return created;
    };
    alarm('BackupStale', {
      alarmName: 'backup-stale',
      alarmDescription: `No successful world backup in over ${THRESHOLDS.backupAgeSeconds / 60} minutes while the server is running. Check: mc logs backup`,
      metric: backupAge,
      threshold: THRESHOLDS.backupAgeSeconds,
      comparisonOperator: cw.ComparisonOperator.GREATER_THAN_THRESHOLD,
      evaluationPeriods: 2,
      treatMissingData: cw.TreatMissingData.NOT_BREACHING, // no data = server off
    });
    alarm('BackupFailures', {
      alarmName: 'backup-failures',
      alarmDescription: 'Two or more world backups failed in the last 30 minutes. Check: mc logs backup',
      metric: mc('BackupFailure', 'Sum', cdk.Duration.minutes(30)),
      threshold: 2,
      comparisonOperator: cw.ComparisonOperator.GREATER_THAN_OR_EQUAL_TO_THRESHOLD,
      evaluationPeriods: 1,
      treatMissingData: cw.TreatMissingData.NOT_BREACHING,
    });
    alarm('Lag', {
      alarmName: 'lag',
      alarmDescription: `The server is lagging (average tick time over ${THRESHOLDS.tickMs} ms for 15 minutes). Consider size: large in server.yaml.`,
      metric: tick,
      threshold: THRESHOLDS.tickMs,
      comparisonOperator: cw.ComparisonOperator.GREATER_THAN_THRESHOLD,
      evaluationPeriods: 3,
      treatMissingData: cw.TreatMissingData.NOT_BREACHING,
    });
    alarm('LongRunning', {
      alarmName: 'running-long',
      alarmDescription: `Reminder: the server has been running for ${THRESHOLDS.longRunningHours}+ hours (it never stops by itself outside the schedule). Stop it with: mc stop`,
      metric: serverUp,
      threshold: 55, // minutes up per hour ≈ continuously
      comparisonOperator: cw.ComparisonOperator.GREATER_THAN_OR_EQUAL_TO_THRESHOLD,
      evaluationPeriods: THRESHOLDS.longRunningHours,
      datapointsToAlarm: THRESHOLDS.longRunningHours,
      treatMissingData: cw.TreatMissingData.NOT_BREACHING,
    });
    alarm('ScheduleErrors', {
      alarmName: 'schedule-errors',
      alarmDescription: 'A scheduled start, stop or update check failed or was dropped. The server may not have started/stopped on time: check mc status.',
      metric: new cw.MathExpression({
        expression: 'FILL(e, 0) + FILL(d, 0)',
        usingMetrics: { e: schedulerErrors, d: schedulerDropped },
        period: cdk.Duration.minutes(5),
        label: 'Schedule errors',
      }),
      threshold: 1,
      comparisonOperator: cw.ComparisonOperator.GREATER_THAN_OR_EQUAL_TO_THRESHOLD,
      evaluationPeriods: 1,
      treatMissingData: cw.TreatMissingData.NOT_BREACHING,
    });
    alarm('ReconcilerErrors', {
      alarmName: 'schedule-sync-errors',
      alarmDescription: 'The schedule could not be synced. Upcoming sessions may be missing after a few days: check the reconciler logs.',
      metric: reconcilerErrors,
      threshold: 1,
      comparisonOperator: cw.ComparisonOperator.GREATER_THAN_OR_EQUAL_TO_THRESHOLD,
      evaluationPeriods: 1,
      treatMissingData: cw.TreatMissingData.NOT_BREACHING,
    });

    // Crash notification: the Minecraft container exited on its own (not a normal stop by the service).
    new events.Rule(this, 'ServerCrashed', {
      description: `Minecraft ${server}: email when the server task stops unexpectedly`,
      eventPattern: {
        source: ['aws.ecs'],
        detailType: ['ECS Task State Change'],
        detail: {
          clusterArn: [props.cluster.clusterArn],
          group: [`service:${serviceNameFor(server)}`],
          lastStatus: ['STOPPED'],
          stopCode: ['EssentialContainerExited', 'TaskFailedToStart'],
        },
      },
      targets: [new eventTargets.SnsTopic(props.alertTopic, {
        message: events.RuleTargetInput.fromText(
          `The Minecraft server (${server}) stopped unexpectedly: ${events.EventField.fromPath('$.detail.stoppedReason')}. `
          + 'ECS will try to start it again. If this repeats, check: mc logs',
        ),
      })],
    });

    // ------------------------------------------------------------------------------------------- budget
    const budgetSubscribers: budgets.CfnBudget.SubscriberProperty[] = [{ subscriptionType: 'SNS', address: props.alertTopic.topicArn }];
    if (props.budgetEmail) {
      budgetSubscribers.push({ subscriptionType: 'EMAIL', address: props.budgetEmail });
    }
    props.alertTopic.addToResourcePolicy(new iam.PolicyStatement({
      sid: 'AllowBudgetsToPublish',
      principals: [new iam.ServicePrincipal('budgets.amazonaws.com')],
      actions: ['sns:Publish'],
      resources: [props.alertTopic.topicArn],
      conditions: { StringEquals: { 'aws:SourceAccount': cdk.Stack.of(this).account } },
    }));
    new budgets.CfnBudget(this, 'Budget', {
      budget: {
        budgetName: `minecraft-${server}-monthly`,
        budgetType: 'COST',
        timeUnit: 'MONTHLY',
        budgetLimit: { amount: props.monthlyBudgetUsd, unit: 'USD' },
      },
      notificationsWithSubscribers: [
        { notification: { notificationType: 'ACTUAL', comparisonOperator: 'GREATER_THAN', threshold: 80, thresholdType: 'PERCENTAGE' }, subscribers: budgetSubscribers },
        { notification: { notificationType: 'FORECASTED', comparisonOperator: 'GREATER_THAN', threshold: 100, thresholdType: 'PERCENTAGE' }, subscribers: budgetSubscribers },
      ],
    });

    // -------------------------------------------------------------------------------- health dashboard
    const logGroupName = props.logGroup.logGroupName;
    this.healthDashboard = new cw.Dashboard(this, 'Health', {
      dashboardName: `Minecraft-${server}-Health`,
      defaultInterval: cdk.Duration.days(1),
    });
    this.healthDashboard.addWidgets(
      new cw.TextWidget({
        width: 24, height: 3,
        markdown: [
          `# Minecraft server: ${server}`,
          `**Address:** \`${props.serverAddress}\` · **Start:** \`mc start\` · **Stop:** \`mc stop\` · **Status:** \`mc status\``,
          'Graphs are empty while the server is off; that is normal.',
        ].join('\n\n'),
      }),
    );
    this.healthDashboard.addWidgets(
      new cw.SingleValueWidget({ title: 'Right now', width: 8, height: 4, metrics: [instances, players], sparkline: true }),
      new cw.AlarmStatusWidget({ title: 'Alarms', width: 16, height: 4, alarms: this.alarms }),
    );
    this.healthDashboard.addWidgets(
      new cw.GraphWidget({ title: 'Players online', width: 12, left: [players], leftYAxis: { min: 0 } }),
      new cw.GraphWidget({
        title: 'Server speed (tick time, lower is better)', width: 12, left: [tick], leftYAxis: { min: 0 },
        leftAnnotations: [{ value: THRESHOLDS.tickMs, label: 'Lag above this', color: '#d62728' }],
      }),
    );
    this.healthDashboard.addWidgets(
      new cw.GraphWidget({
        title: 'Minutes since last backup', width: 8,
        left: [new cw.MathExpression({ expression: 'age / 60', usingMetrics: { age: backupAge }, label: 'Minutes', period: cdk.Duration.minutes(5) })],
        leftYAxis: { min: 0 },
        leftAnnotations: [{ value: THRESHOLDS.backupAgeSeconds / 60, label: 'Alarm', color: '#d62728' }],
      }),
      new cw.GraphWidget({ title: 'Backups', width: 8, left: [backupOk, backupFail], stacked: true, leftYAxis: { min: 0 } }),
      new cw.GraphWidget({ title: 'CPU and memory (%)', width: 8, left: [cpu, mem], leftYAxis: { min: 0, max: 100 } }),
    );
    this.healthDashboard.addWidgets(
      new cw.GraphWidget({ title: 'Schedules', width: 12, left: [schedulerAttempts], right: [schedulerErrors, schedulerDropped] }),
      new cw.GraphWidget({ title: 'Server machine', width: 12, left: [instances], leftYAxis: { min: 0, max: 1 } }),
    );
    this.healthDashboard.addWidgets(
      new cw.LogQueryWidget({
        title: 'Updates and restores', width: 24, height: 5, logGroupNames: [logGroupName],
        view: cw.LogQueryVisualizationType.TABLE,
        queryLines: [
          'fields @timestamp, @logStream, @message',
          'filter @logStream like /^(update|restore)/',
          'filter @message like /Update check result|Updated |Restored |restore failed|Preparing world|refus/',
          'sort @timestamp desc',
          'limit 20',
        ],
      }),
    );
    this.healthDashboard.addWidgets(
      new cw.LogQueryWidget({
        title: 'Who tried to connect (same data: mc connections)', width: 24, height: 6, logGroupNames: [logGroupName],
        view: cw.LogQueryVisualizationType.TABLE,
        queryLines: [
          'fields @timestamp',
          'filter @logStream like /^minecraft/',
          'parse @message /Server thread\\/INFO\\]: (?<player>[A-Za-z0-9_]{1,16}) ?[\\[(]\\/(?<ip>[0-9.]+):[0-9]+[\\])] (?<result>(lost connection|logged in).*)/',
          'filter ispresent(ip)',
          'display @timestamp, player, ip, result',
          'sort @timestamp desc',
          'limit 50',
        ],
      }),
    );
    this.healthDashboard.addWidgets(
      new cw.LogQueryWidget({
        title: 'Recent errors and warnings', width: 24, height: 6, logGroupNames: [logGroupName],
        view: cw.LogQueryVisualizationType.TABLE,
        queryLines: [
          'fields @timestamp, @logStream, @message',
          'filter @message like /ERROR|WARN|Exception|FAILED/',
          'filter @message not like /"_aws"/',
          'sort @timestamp desc',
          'limit 50',
        ],
      }),
    );

    // --------------------------------------------------------------------------------- costs dashboard
    const billing = (serviceName?: string, label?: string) => new cw.Metric({
      namespace: 'AWS/Billing', metricName: 'EstimatedCharges',
      dimensionsMap: serviceName ? { Currency: 'USD', ServiceName: serviceName } : { Currency: 'USD' },
      statistic: 'Maximum', period: cdk.Duration.hours(6), region: 'us-east-1', label,
    });
    const total = billing(undefined, 'Month to date (USD)');
    const byService = new cw.SearchExpression({
      expression: "SEARCH('{AWS/Billing,Currency,ServiceName} MetricName=\"EstimatedCharges\"', 'Maximum', 21600)",
      searchRegion: 'us-east-1',
    });
    const hoursThisPeriod = new cw.MathExpression({
      expression: 'up / 60',
      usingMetrics: { up: mc('ServerUp', 'Sum', cdk.Duration.days(1)) },
      label: 'Server hours',
      period: cdk.Duration.days(1),
    });
    const bucketSize = new cw.MathExpression({
      expression: 'size / 1048576',
      usingMetrics: {
        size: new cw.Metric({
          namespace: 'AWS/S3', metricName: 'BucketSizeBytes', statistic: 'Average', period: cdk.Duration.days(1),
          dimensionsMap: { BucketName: props.bucket.bucketName, StorageType: 'StandardStorage' },
        }),
      },
      label: 'Backups (MB)',
      period: cdk.Duration.days(1),
    });
    const bucketObjects = new cw.Metric({
      namespace: 'AWS/S3', metricName: 'NumberOfObjects', statistic: 'Average', period: cdk.Duration.days(1),
      dimensionsMap: { BucketName: props.bucket.bucketName, StorageType: 'AllStorageTypes' }, label: 'Backup files',
    });

    this.costsDashboard = new cw.Dashboard(this, 'Costs', {
      dashboardName: `Minecraft-${server}-Costs`,
      defaultInterval: cdk.Duration.days(30),
    });
    this.costsDashboard.addWidgets(
      new cw.TextWidget({
        width: 24, height: 4,
        markdown: [
          `# Costs: ${server}`,
          `Budget: **$${props.monthlyBudgetUsd}/month** (email at 80% spent and when the forecast goes over). `
          + 'Expected: about **$6/month** (Elastic IP ~$3.65 + server hours + a few cents of storage).',
          'Billing numbers update about every 6 hours and cover the **whole AWS account**. If these graphs are empty, '
          + 'turn on *Billing → Billing preferences → Receive CloudWatch billing alerts* once.',
        ].join('\n\n'),
      }),
    );
    this.costsDashboard.addWidgets(
      new cw.SingleValueWidget({ title: 'Spent this month (account)', width: 8, height: 5, metrics: [total], setPeriodToTimeRange: false }),
      new cw.SingleValueWidget({
        title: 'Server hours in this time range', width: 8, height: 5, setPeriodToTimeRange: true,
        metrics: [new cw.MathExpression({
          expression: 'up / 60', usingMetrics: { up: mc('ServerUp', 'Sum', cdk.Duration.days(1)) }, label: 'Hours',
          period: cdk.Duration.days(1),
        })],
      }),
      new cw.SingleValueWidget({ title: 'Backups stored', width: 8, height: 5, metrics: [bucketSize, bucketObjects] }),
    );
    this.costsDashboard.addWidgets(
      new cw.GraphWidget({ title: 'Month-to-date charges by service (USD)', width: 16, height: 8, left: [byService], legendPosition: cw.LegendPosition.RIGHT }),
      new cw.GraphWidget({ title: 'Month-to-date total (USD)', width: 8, height: 8, left: [total],
        leftAnnotations: [{ value: props.monthlyBudgetUsd, label: 'Budget', color: '#d62728' }] }),
    );
    this.costsDashboard.addWidgets(
      new cw.GraphWidget({ title: 'Server hours per day', width: 12, left: [hoursThisPeriod], leftYAxis: { min: 0 } }),
      new cw.GraphWidget({ title: 'Backup storage (MB)', width: 12, left: [bucketSize], leftYAxis: { min: 0 } }),
    );
  }
}
