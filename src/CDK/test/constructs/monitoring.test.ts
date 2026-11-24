import { Match, Template } from 'aws-cdk-lib/assertions';
import { THRESHOLDS } from '../../lib/constructs/monitoring';
import { synthServer } from '../helpers';

/** Dashboard body with tokens flattened to text, parsed into widgets. */
function dashboard(template: Template, name: string): { widgets: Array<Record<string, any>>; raw: string } {
  const d = Object.values(template.findResources('AWS::CloudWatch::Dashboard')).find((r) => r.Properties.DashboardName === name);
  expect(d).toBeDefined();
  const body = d!.Properties.DashboardBody;
  const raw = typeof body === 'string' ? body
    : (body['Fn::Join'][1] as unknown[]).map((p) => (typeof p === 'string' ? p : '"TOKEN"')).join('');
  // Tokens were replaced inside strings; make the JSON parseable by collapsing "..."TOKEN"..." artifacts.
  const parsable = raw.replace(/""TOKEN""/g, '"TOKEN"').replace(/([^\\])"TOKEN"(?=[^,:}\]])/g, '$1TOKEN');
  let widgets: Array<Record<string, any>> = [];
  try {
    widgets = JSON.parse(parsable).widgets;
  } catch {
    widgets = [];
  }
  return { widgets, raw };
}

/**
 * Alarm properties, with MetricName/Namespace/Period lifted to the top level even when CDK renders the metric
 * in the `Metrics` form (it does that when a metric has a label).
 */
function alarm(template: Template, suffix: string): Record<string, any> {
  const a = Object.values(template.findResources('AWS::CloudWatch::Alarm'))
    .find((r) => r.Properties.AlarmName === `minecraft-friends-${suffix}`);
  expect(a).toBeDefined();
  const p = { ...a!.Properties };
  const stat = p.Metrics?.length === 1 ? p.Metrics[0].MetricStat : undefined;
  if (stat) {
    p.MetricName = stat.Metric.MetricName;
    p.Namespace = stat.Metric.Namespace;
    p.Period = stat.Period;
  }
  return p;
}

describe('Monitoring', () => {
  const { template } = synthServer({ alerts: { email: 'owner@example.com', monthlyBudgetUsd: 15 } });

  describe('Health dashboard', () => {
    const { raw } = dashboard(template, 'Minecraft-friends-Health');

    test.each([
      ['players online', '"Minecraft","PlayersOnline","Server","friends"'],
      ['tick time', '"Minecraft","TickTimeMs","Server","friends"'],
      ['backup age', '"LastBackupAgeSeconds"'],
      ['backup results', '"BackupSuccess"'],
      ['ECS CPU', '"AWS/ECS","CPUUtilization"'],
      ['ECS memory', '"AWS/ECS","MemoryUtilization"'],
      ['server machine', '"AWS/AutoScaling","GroupInServiceInstances"'],
      ['schedules', '"AWS/Scheduler","InvocationAttemptCount"'],
      ['schedule errors', '"AWS/Scheduler","TargetErrorCount"'],
      ['alarm status', '"type":"alarm"'],
      ['error log query', 'filter @message like /ERROR|WARN|Exception|FAILED/'],
      ['update/restore log query', 'filter @logStream like /^(update|restore)/'],
      ['connection attempts', 'Who tried to connect'],
      ['how-to text', 'mc start'],
    ])('shows %s', (_name, fragment) => {
      expect(raw).toContain(fragment);
    });

    test('lag and backup-age thresholds are drawn on the graphs', () => {
      expect(raw).toContain(`"value":${THRESHOLDS.tickMs}`);
      expect(raw).toContain(`"value":${THRESHOLDS.backupAgeSeconds / 60}`);
    });
  });

  describe('Costs dashboard', () => {
    const { raw } = dashboard(template, 'Minecraft-friends-Costs');

    test.each([
      ['account total', '"AWS/Billing","EstimatedCharges","Currency","USD"'],
      ['per-service search', 'SEARCH(\'{AWS/Billing,Currency,ServiceName} MetricName=\\"EstimatedCharges\\"'],
      ['server hours', '"ServerUp"'],
      ['backup storage', '"AWS/S3","BucketSizeBytes"'],
      ['backup object count', '"NumberOfObjects"'],
      ['budget line', '"label":"Budget"'],
      ['billing-alerts setup hint', 'Receive CloudWatch billing alerts'],
    ])('shows %s', (_name, fragment) => {
      expect(raw).toContain(fragment);
    });

    test('billing metrics are read in us-east-1 (the only region that has them)', () => {
      expect(raw).toMatch(/"region":"us-east-1"/);
    });
  });

  describe('alarms (all notify the alert topic)', () => {
    test('every alarm emails the operator', () => {
      const alarms = Object.values(template.findResources('AWS::CloudWatch::Alarm'));
      expect(alarms.length).toBe(6);
      for (const a of alarms) {
        expect(JSON.stringify(a.Properties.AlarmActions)).toContain('AlertsTopic');
        expect(a.Properties.TreatMissingData).toBe('notBreaching'); // a stopped server is not an emergency
      }
    });

    test('backup older than 30 minutes', () => {
      const a = alarm(template, 'backup-stale');
      expect(a).toMatchObject({ MetricName: 'LastBackupAgeSeconds', Namespace: 'Minecraft', Threshold: 1800,
        ComparisonOperator: 'GreaterThanThreshold', EvaluationPeriods: 2 });
    });

    test('repeated backup failures', () => {
      expect(alarm(template, 'backup-failures')).toMatchObject({ MetricName: 'BackupFailure', Threshold: 2, Period: 1800 });
    });

    test('lag over 50 ms for 15 minutes', () => {
      expect(alarm(template, 'lag')).toMatchObject({ MetricName: 'TickTimeMs', Threshold: 50, EvaluationPeriods: 3, Period: 300 });
    });

    test('running for 8 hours is a reminder, not a stop', () => {
      const a = alarm(template, 'running-long');
      expect(a).toMatchObject({ MetricName: 'ServerUp', Period: 3600, EvaluationPeriods: 8, DatapointsToAlarm: 8 });
      expect(a.AlarmDescription).toContain('mc stop');
      expect(JSON.stringify(a.AlarmActions)).not.toMatch(/ecs|autoscaling/i);
    });

    test('schedule failures and sync errors', () => {
      const sched = alarm(template, 'schedule-errors');
      expect(JSON.stringify(sched.Metrics)).toContain('TargetErrorCount');
      expect(JSON.stringify(sched.Metrics)).toContain('InvocationDroppedCount');
      expect(alarm(template, 'schedule-sync-errors')).toMatchObject({ MetricName: 'Errors', Namespace: 'AWS/Lambda' });
    });
  });

  test('crash notification for unexpected task stops of this service only', () => {
    template.hasResourceProperties('AWS::Events::Rule', {
      EventPattern: Match.objectLike({
        source: ['aws.ecs'],
        'detail-type': ['ECS Task State Change'],
        detail: Match.objectLike({
          group: ['service:minecraft-friends'],
          lastStatus: ['STOPPED'],
          stopCode: ['EssentialContainerExited', 'TaskFailedToStart'],
        }),
      }),
    });
  });

  test('monthly budget emails at 80% actual and 100% forecast', () => {
    template.hasResourceProperties('AWS::Budgets::Budget', {
      Budget: { BudgetName: 'minecraft-friends-monthly', BudgetType: 'COST', TimeUnit: 'MONTHLY', BudgetLimit: { Amount: 15, Unit: 'USD' } },
      NotificationsWithSubscribers: [
        Match.objectLike({
          Notification: { NotificationType: 'ACTUAL', ComparisonOperator: 'GREATER_THAN', Threshold: 80, ThresholdType: 'PERCENTAGE' },
          Subscribers: Match.arrayWith([{ SubscriptionType: 'EMAIL', Address: 'owner@example.com' }]),
        }),
        Match.objectLike({ Notification: Match.objectLike({ NotificationType: 'FORECASTED', Threshold: 100 }) }),
      ],
    });
  });

  test('AWS Budgets may publish to the alert topic', () => {
    template.hasResourceProperties('AWS::SNS::TopicPolicy', {
      PolicyDocument: { Statement: Match.arrayWith([Match.objectLike({ Sid: 'AllowBudgetsToPublish', Principal: { Service: 'budgets.amazonaws.com' } })]) },
    });
  });

  test('the ASG publishes the in-service instance metric', () => {
    template.hasResourceProperties('AWS::AutoScaling::AutoScalingGroup', {
      MetricsCollection: [{ Granularity: '1Minute', Metrics: ['GroupInServiceInstances'] }],
    });
  });

  test('dashboard URLs are stack outputs', () => {
    const outputs = template.toJSON().Outputs;
    expect(outputs.HealthDashboardUrl.Value).toContain('#dashboards/dashboard/Minecraft-friends-Health');
    expect(outputs.CostsDashboardUrl.Value).toContain('Minecraft-friends-Costs');
  });

  test('dashboards: false skips monitoring entirely', () => {
    const t = synthServer({ dashboards: false }).template;
    t.resourceCountIs('AWS::CloudWatch::Dashboard', 0);
    t.resourceCountIs('AWS::CloudWatch::Alarm', 0);
  });
});
