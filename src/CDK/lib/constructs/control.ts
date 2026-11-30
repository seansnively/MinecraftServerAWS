import * as cdk from 'aws-cdk-lib/core';
import * as ec2 from 'aws-cdk-lib/aws-ec2';
import * as iam from 'aws-cdk-lib/aws-iam';
import * as lambda from 'aws-cdk-lib/aws-lambda';
import * as logs from 'aws-cdk-lib/aws-logs';
import * as s3 from 'aws-cdk-lib/aws-s3';
import * as ssm from 'aws-cdk-lib/aws-ssm';
import { Construct } from 'constructs';
import { clusterNameFor, serviceNameFor } from './compute';
import { paramPrefix } from './runtime-config';
import { worldPrefix } from './storage';
import { Updater } from './updater';

export interface ControlProps {
  readonly serverName: string;
  readonly stackName: string;
  readonly bucket: s3.IBucket;
  readonly logGroup: logs.ILogGroup;
  readonly reconciler: lambda.IFunction;
  readonly updater: Updater;
  readonly allowedIps: ec2.IPrefixList;
}

/**
 * Manual controls that don't need the `mc` scripts, plus the IAM policy for the person operating the server.
 *
 * - **Console buttons:** SSM Automation runbooks `Minecraft-<server>-Start` / `-Stop`
 *   (Systems Manager → Automation → Execute). They set the service's desiredCount and wait until it's done.
 *   They run with the caller's own permissions (no extra role).
 * - **Operator policy** `minecraft-<server>-operator`: everything the `mc` commands, runbooks and dashboards
 *   need, for this server only. Attach it to the operator's IAM user/role (or permission set).
 *   Deploying (`mc deploy`) still needs administrator rights.
 */
export class Control extends Construct {
  public readonly startRunbook: ssm.CfnDocument;
  public readonly stopRunbook: ssm.CfnDocument;
  public readonly operatorPolicy: iam.ManagedPolicy;

  constructor(scope: Construct, id: string, props: ControlProps) {
    super(scope, id);
    const stack = cdk.Stack.of(this);
    const server = props.serverName;
    const cluster = clusterNameFor(server);
    const service = serviceNameFor(server);

    const runbook = (rid: string, name: string, desired: 0 | 1, description: string) =>
      new ssm.CfnDocument(this, rid, {
        name,
        documentType: 'Automation',
        documentFormat: 'JSON',
        updateMethod: 'NewVersion', // named documents can't be replaced in place
        content: {
          schemaVersion: '0.3',
          description,
          mainSteps: [
            {
              name: desired ? 'StartServer' : 'StopServer',
              action: 'aws:executeAwsApi',
              inputs: { Service: 'ecs', Api: 'UpdateService', cluster, service, desiredCount: desired },
            },
            {
              name: desired ? 'WaitUntilRunning' : 'WaitUntilNoLongerRunning',
              action: 'aws:waitForAwsResourceProperty',
              timeoutSeconds: 900,
              inputs: {
                Service: 'ecs', Api: 'DescribeServices', cluster, services: [service],
                PropertySelector: '$.services[0].runningCount', DesiredValues: [`${desired}`],
              },
            },
          ],
        },
      });

    this.startRunbook = runbook('StartRunbook', `Minecraft-${server}-Start`, 1,
      `Start the Minecraft server '${server}'. Players can join 3-6 minutes after this finishes.`);
    this.stopRunbook = runbook('StopRunbook', `Minecraft-${server}-Stop`, 0,
      `Stop the Minecraft server '${server}'. Players are disconnected and the final backup is uploaded for 1-3 minutes after this finishes; 'mc status' shows STOPPING until then.`);

    const arn = (service_: string, resource: string, resourceName?: string) =>
      stack.formatArn({ service: service_, resource, resourceName });
    const root = worldPrefix(server);
    const td = props.updater.taskDefinition;

    this.operatorPolicy = new iam.ManagedPolicy(this, 'OperatorPolicy', {
      managedPolicyName: `minecraft-${server}-operator`,
      description: `Operate the Minecraft server '${server}' (mc commands, console runbooks, dashboards). Not for deploying.`,
      statements: [
        new iam.PolicyStatement({
          sid: 'ReadStack',
          actions: ['cloudformation:DescribeStacks'],
          resources: [arn('cloudformation', 'stack', `${props.stackName}/*`)],
        }),
        new iam.PolicyStatement({
          sid: 'FindServers',
          actions: ['cloudformation:ListStacks'],
          resources: ['*'], // ListStacks has no resource-level permissions; it returns stack names and status only
        }),
        new iam.PolicyStatement({
          sid: 'Settings',
          actions: ['ssm:GetParameter', 'ssm:GetParameters', 'ssm:PutParameter'],
          resources: [arn('ssm', 'parameter', `${paramPrefix(server).slice(1)}/*`)],
        }),
        new iam.PolicyStatement({
          sid: 'StartStop',
          actions: ['ecs:DescribeServices', 'ecs:UpdateService'],
          resources: [arn('ecs', 'service', `${cluster}/${service}`)],
        }),
        new iam.PolicyStatement({
          sid: 'TaskStatus',
          actions: ['ecs:ListTasks', 'ecs:DescribeTasks'],
          resources: ['*'],
          conditions: { ArnEquals: { 'ecs:cluster': arn('ecs', 'cluster', cluster) } },
        }),
        new iam.PolicyStatement({
          sid: 'RunUpdateCheck',
          actions: ['ecs:RunTask'],
          resources: [arn('ecs', 'task-definition', `${td.family}:*`)],
          conditions: { ArnEquals: { 'ecs:cluster': arn('ecs', 'cluster', cluster) } },
        }),
        new iam.PolicyStatement({
          sid: 'PassUpdaterRoles',
          actions: ['iam:PassRole'],
          resources: [td.taskRole.roleArn, td.obtainExecutionRole().roleArn],
          conditions: { StringEquals: { 'iam:PassedToService': 'ecs-tasks.amazonaws.com' } },
        }),
        new iam.PolicyStatement({
          sid: 'CheckSchedule',
          actions: ['lambda:InvokeFunction'],
          resources: [props.reconciler.functionArn],
        }),
        new iam.PolicyStatement({
          sid: 'ListWorlds',
          actions: ['s3:ListBucket'],
          resources: [props.bucket.bucketArn],
          conditions: { StringLike: { 's3:prefix': [`${root}*`] } },
        }),
        new iam.PolicyStatement({
          sid: 'ManageWorlds',
          actions: ['s3:GetObject', 's3:PutObject', 's3:DeleteObject', 's3:GetObjectTagging', 's3:PutObjectTagging'],
          resources: [props.bucket.arnForObjects(`${root}*`)],
        }),
        new iam.PolicyStatement({
          sid: 'Logs',
          actions: ['logs:FilterLogEvents', 'logs:GetLogEvents', 'logs:StartLiveTail', 'logs:DescribeLogStreams',
            'logs:StartQuery', 'logs:GetQueryResults'],
          resources: [props.logGroup.logGroupArn, `${props.logGroup.logGroupArn}:*`],
        }),
        new iam.PolicyStatement({
          sid: 'IpAllowList',
          actions: ['ec2:GetManagedPrefixListEntries', 'ec2:ModifyManagedPrefixList'],
          resources: [arn('ec2', 'prefix-list', props.allowedIps.prefixListId)],
        }),
        new iam.PolicyStatement({
          sid: 'IpAllowListVersion',
          actions: ['ec2:DescribeManagedPrefixLists'],
          resources: ['*'], // Describe* has no resource-level permissions
        }),
        new iam.PolicyStatement({
          sid: 'DescribeLogGroups',
          actions: ['logs:DescribeLogGroups'],
          resources: ['*'],
        }),
        new iam.PolicyStatement({
          sid: 'ConsoleRunbooks',
          actions: ['ssm:StartAutomationExecution'],
          resources: [
            arn('ssm', 'automation-definition', `Minecraft-${server}-Start:*`),
            arn('ssm', 'automation-definition', `Minecraft-${server}-Stop:*`),
            arn('ssm', 'document', `Minecraft-${server}-Start`),
            arn('ssm', 'document', `Minecraft-${server}-Stop`),
          ],
        }),
        new iam.PolicyStatement({
          sid: 'RunbookStatusAndDashboards',
          actions: ['ssm:GetAutomationExecution', 'ssm:DescribeAutomationExecutions', 'ssm:ListDocuments',
            'ssm:DescribeDocument', 'cloudwatch:GetDashboard', 'cloudwatch:ListDashboards', 'cloudwatch:GetMetricData',
            'cloudwatch:DescribeAlarms'],
          resources: ['*'], // these read-only actions don't support resource-level permissions
        }),
      ],
    });
    cdk.Validations.of(this.operatorPolicy).acknowledge({
      id: 'AwsSolutions-IAM5',
      reason: 'Wildcards are limited to this server (SSM path, S3 prefix, log group, task family, runbook versions) '
        + 'or to read-only actions without resource-level permissions (ECS task status is cluster-conditioned).',
    });
  }
}
