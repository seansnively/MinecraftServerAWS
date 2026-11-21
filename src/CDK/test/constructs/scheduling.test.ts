import { Match, Template } from 'aws-cdk-lib/assertions';
import { synthServer } from '../helpers';

type Statement = { Action: string | string[]; Resource: unknown; Condition?: unknown };

function statementsOf(template: Template, logicalIdPart: string): Statement[] {
  return Object.entries(template.findResources('AWS::IAM::Policy'))
    .filter(([id]) => id.includes(logicalIdPart))
    .flatMap(([, p]) => p.Properties.PolicyDocument.Statement as Statement[]);
}

function reconcilerEnv(template: Template): Record<string, unknown> {
  const fns = Object.values(template.findResources('AWS::Lambda::Function'))
    .filter((f) => f.Properties.Handler?.startsWith('com.minecraftaws.lambdas.schedule'));
  expect(fns).toHaveLength(1);
  return fns[0].Properties.Environment.Variables;
}

describe('Scheduling', () => {
  const { template } = synthServer();

  test('reconciler is a Java 25 arm64 Lambda, serialized to one concurrent run', () => {
    template.hasResourceProperties('AWS::Lambda::Function', {
      Handler: 'com.minecraftaws.lambdas.schedule.ScheduleReconcilerHandler::handleRequest',
      Runtime: 'java25',
      Architectures: ['arm64'],
      ReservedConcurrentExecutions: 1,
      MemorySize: 1024,
    });
  });

  test('reconciler gets every setting it needs', () => {
    const env = reconcilerEnv(template);
    expect(Object.keys(env).sort()).toEqual(expect.arrayContaining([
      'ALERT_TOPIC_ARN', 'CLUSTER_ARN', 'INCLUDE_UPDATES', 'SCHEDULER_ROLE_ARN', 'SCHEDULE_GROUP', 'SCHEDULE_PARAMETER',
      'SERVICE_NAME', 'UPDATER_SECURITY_GROUP', 'UPDATER_SUBNETS', 'UPDATER_TASK_DEFINITION_ARN',
    ]));
    expect(env.SCHEDULE_GROUP).toBe('minecraft-friends');
    expect(env.SCHEDULE_PARAMETER).toBe('/minecraft/friends/schedule');
    expect(env.INCLUDE_UPDATES).toBe('true');
  });

  test('pinned version policy disables pre-open updates', () => {
    const pinned = synthServer({ minecraft: { versionPolicy: 'pinned' } }).template;
    expect(reconcilerEnv(pinned).INCLUDE_UPDATES).toBe('false');
  });

  test('dedicated schedule group owned by the reconciler', () => {
    template.hasResourceProperties('AWS::Scheduler::ScheduleGroup', { Name: 'minecraft-friends' });
  });

  test('runs when the schedule parameter changes', () => {
    template.hasResourceProperties('AWS::Events::Rule', {
      EventPattern: {
        source: ['aws.ssm'],
        'detail-type': ['Parameter Store Change'],
        detail: { name: ['/minecraft/friends/schedule'], operation: ['Create', 'Update'] },
      },
    });
  });

  test('runs nightly at 03:30 US Eastern', () => {
    template.hasResourceProperties('AWS::Scheduler::Schedule', {
      ScheduleExpression: 'cron(30 3 * * ? *)',
      ScheduleExpressionTimezone: 'America/New_York',
      Target: Match.objectLike({ Input: '{"source":"nightly"}' }),
    });
  });

  test('runs once on deploy', () => {
    template.resourceCountIs('Custom::Trigger', 1);
  });

  test('scheduler role can only start/stop this service and run the updater', () => {
    const s = statementsOf(template, 'SchedulingSchedulerRole');
    const actions = s.flatMap((x) => [x.Action].flat());
    expect(actions.sort()).toEqual(['ecs:RunTask', 'ecs:TagResource', 'ecs:UpdateService', 'iam:PassRole']);
    const run = s.find((x) => x.Action === 'ecs:RunTask')!;
    expect(JSON.stringify(run.Resource)).toContain(':task-definition/');
    expect(Object.keys((run.Condition as { ArnEquals: object }).ArnEquals)).toEqual(['ecs:cluster']);
    expect(JSON.stringify(s.find((x) => x.Action === 'ecs:UpdateService')!.Resource)).not.toBe('"*"');
  });

  test('scheduler role trusts only EventBridge Scheduler in this account', () => {
    template.hasResourceProperties('AWS::IAM::Role', {
      Description: 'Minecraft friends: scheduled start/stop/update',
      AssumeRolePolicyDocument: {
        Statement: [Match.objectLike({
          Principal: { Service: 'scheduler.amazonaws.com' },
          Condition: { StringEquals: { 'aws:SourceAccount': '111111111111' } },
        })],
      },
    });
  });

  test('reconciler may only manage schedules in its own group', () => {
    const s = statementsOf(template, 'SchedulingReconciler');
    const crud = s.find((x) => JSON.stringify(x.Action).includes('scheduler:CreateSchedule'))!;
    expect(JSON.stringify(crud.Resource)).toContain(':schedule/minecraft-friends/*');
    const pass = s.find((x) => x.Action === 'iam:PassRole')!;
    expect(pass.Condition).toEqual({ StringEquals: { 'iam:PassedToService': 'scheduler.amazonaws.com' } });
  });
});

describe('Updater', () => {
  const { template } = synthServer();

  test('is a small ARM Fargate task running the sidecar in update mode', () => {
    const tds = Object.values(template.findResources('AWS::ECS::TaskDefinition'))
      .filter((t) => (t.Properties.RequiresCompatibilities as string[]).includes('FARGATE'));
    expect(tds).toHaveLength(1);
    const td = tds[0].Properties;
    expect(td).toMatchObject({ Cpu: '256', Memory: '512', NetworkMode: 'awsvpc',
      RuntimePlatform: { CpuArchitecture: 'ARM64', OperatingSystemFamily: 'LINUX' } });
    const c = td.ContainerDefinitions[0];
    expect(c.Command).toEqual(['update']);
    const env = Object.fromEntries(c.Environment.map((e: { Name: string; Value: string }) => [e.Name, e.Value]));
    expect(env).toMatchObject({ VERSION_POLICY: 'auto', IMAGE_JAVA_VERSION: '25', SERVER_NAME: 'friends' });
  });

  test('may write only the version parameter', () => {
    const put = statementsOf(template, 'UpdaterTaskTaskRole').find((x) => x.Action === 'ssm:PutParameter')!;
    expect(JSON.stringify(put.Resource)).toContain(':parameter/minecraft/friends/version');
    expect(JSON.stringify(put.Resource)).not.toContain('restore-key');
  });

  test('security group has no inbound rules', () => {
    template.hasResourceProperties('AWS::EC2::SecurityGroup', {
      GroupDescription: Match.stringLikeRegexp('updater: outbound only'),
      SecurityGroupIngress: Match.absent(),
    });
  });
});

describe('Alerts', () => {
  test('topic enforces TLS; email subscription only when configured', () => {
    const without = synthServer().template;
    without.resourceCountIs('AWS::SNS::Subscription', 0);
    without.hasResourceProperties('AWS::SNS::TopicPolicy', {
      PolicyDocument: { Statement: Match.arrayWith([Match.objectLike({ Effect: 'Deny', Condition: { Bool: { 'aws:SecureTransport': 'false' } } })]) },
    });

    const withEmail = synthServer({ alerts: { email: 'owner@example.com' } }).template;
    withEmail.hasResourceProperties('AWS::SNS::Subscription', { Protocol: 'email', Endpoint: 'owner@example.com' });
  });
});
