import * as fs from 'node:fs';
import * as path from 'node:path';
import { Template } from 'aws-cdk-lib/assertions';
import { synthServer } from '../helpers';

type Statement = { Sid?: string; Action: string | string[]; Resource: unknown; Condition?: unknown };

function operatorStatements(template: Template): Statement[] {
  const p = Object.values(template.findResources('AWS::IAM::ManagedPolicy'))
    .find((r) => r.Properties.ManagedPolicyName === 'minecraft-friends-operator');
  expect(p).toBeDefined();
  return p!.Properties.PolicyDocument.Statement;
}

function runbook(template: Template, name: string): Record<string, any> {
  const d = Object.values(template.findResources('AWS::SSM::Document')).find((r) => r.Properties.Name === name);
  expect(d).toBeDefined();
  return d!.Properties;
}

/** IAM actions behind each AWS CLI call the `mc` scripts make. */
const CLI_TO_IAM: Record<string, string[]> = {
  'cloudformation describe-stacks': ['cloudformation:DescribeStacks'],
  'cloudformation list-stacks': ['cloudformation:ListStacks'],
  'ssm get-parameter': ['ssm:GetParameter'],
  'ssm put-parameter': ['ssm:PutParameter'],
  'ecs describe-services': ['ecs:DescribeServices'],
  'ecs update-service': ['ecs:UpdateService'],
  'ecs list-tasks': ['ecs:ListTasks'],
  'ecs describe-tasks': ['ecs:DescribeTasks'],
  'ecs run-task': ['ecs:RunTask', 'iam:PassRole'],
  'ecs wait': ['ecs:DescribeTasks'],
  'lambda invoke': ['lambda:InvokeFunction'],
  's3api list-objects-v2': ['s3:ListBucket'],
  's3api copy-object': ['s3:GetObject', 's3:PutObject', 's3:GetObjectTagging', 's3:PutObjectTagging'],
  's3 cp': ['s3:GetObject'],
  's3 rm': ['s3:ListBucket', 's3:DeleteObject'],
  's3 ls': ['s3:ListBucket'],
  'logs filter-log-events': ['logs:FilterLogEvents'],
  'ec2 get-managed-prefix-list-entries': ['ec2:GetManagedPrefixListEntries'],
  'ec2 describe-managed-prefix-lists': ['ec2:DescribeManagedPrefixLists'],
  'ec2 modify-managed-prefix-list': ['ec2:ModifyManagedPrefixList'],
  'logs tail': ['logs:StartLiveTail', 'logs:FilterLogEvents'],
  'sts get-caller-identity': [],
};

describe('Control', () => {
  const { template } = synthServer();

  describe('console runbooks', () => {
    test.each([
      ['Minecraft-friends-Start', 1],
      ['Minecraft-friends-Stop', 0],
    ])('%s sets desiredCount %i and waits for it', (name, desired) => {
      const doc = runbook(template, name as string);
      expect(doc.DocumentType).toBe('Automation');
      expect(doc.UpdateMethod).toBe('NewVersion');
      const [set, wait] = doc.Content.mainSteps;
      expect(set).toMatchObject({
        action: 'aws:executeAwsApi',
        inputs: { Service: 'ecs', Api: 'UpdateService', cluster: 'minecraft-friends', service: 'minecraft-friends', desiredCount: desired },
      });
      expect(wait).toMatchObject({
        action: 'aws:waitForAwsResourceProperty',
        inputs: { Api: 'DescribeServices', PropertySelector: '$.services[0].runningCount', DesiredValues: [`${desired}`] },
      });
      expect(doc.Content.assumeRole).toBeUndefined(); // runs with the caller's permissions
    });
  });

  describe('operator policy', () => {
    const statements = operatorStatements(template);
    const allowed = new Set(statements.flatMap((s) => [s.Action].flat()));

    test('allows every AWS call the bash mc script makes', () => {
      const script = fs.readFileSync(path.join(__dirname, '..', '..', '..', '..', 'scripts', 'mc'), 'utf8');
      const calls = new Set([...script.matchAll(/\b(?:awst|aws_) (cloudformation|ssm|ecs|lambda|s3api|s3|logs|sts|ec2) ([a-z0-9-]+)/g)]
        .map((m) => `${m[1]} ${m[2]}`));
      expect(calls.size).toBeGreaterThan(10);
      for (const call of calls) {
        expect(CLI_TO_IAM).toHaveProperty([call]);
        for (const action of CLI_TO_IAM[call]) {
          expect({ call, action, allowed: allowed.has(action) }).toEqual({ call, action, allowed: true });
        }
      }
    });

    test('the PowerShell script makes the same kinds of calls', () => {
      const ps = fs.readFileSync(path.join(__dirname, '..', '..', '..', '..', 'scripts', 'mc.ps1'), 'utf8');
      const calls = new Set([...ps.matchAll(/@\('(cloudformation|ssm|ecs|lambda|s3api|s3|logs|sts|ec2)', '([a-z0-9-]+)'/g)]
        .map((m) => `${m[1]} ${m[2]}`));
      for (const call of calls) {
        expect(CLI_TO_IAM).toHaveProperty([call]);
      }
    });

    test('allows running the console runbooks', () => {
      const s = statements.find((x) => x.Sid === 'ConsoleRunbooks')!;
      expect(JSON.stringify(s.Resource)).toContain('automation-definition/Minecraft-friends-Start:*');
    });

    test('is scoped to this server', () => {
      const text = JSON.stringify(statements);
      expect(text).toContain(':parameter/minecraft/friends/*');
      expect(text).toContain('/worlds/friends/*');
      expect(text).toContain(':service/minecraft-friends/minecraft-friends');
      const wildcard = statements.filter((s) => s.Resource === '*').map((s) => s.Sid);
      expect(wildcard.sort()).toEqual(['DescribeLogGroups', 'FindServers', 'IpAllowListVersion', 'RunbookStatusAndDashboards', 'TaskStatus']);
    });

    test('cannot deploy or change infrastructure', () => {
      for (const a of allowed) {
        expect(a).not.toMatch(/^(cloudformation:(Create|Update|Delete)|iam:(Create|Put|Attach)|ec2:(?!.*ManagedPrefixList)|s3:\*|.*:\*$)/);
      }
    });
  });

  test('outputs the policy ARN and runbook names', () => {
    const outputs = template.toJSON().Outputs;
    expect(outputs.OperatorPolicyArn).toBeDefined();
    expect(outputs.ConsoleStartStop.Value).toBe('Minecraft-friends-Start / Minecraft-friends-Stop');
  });
});
