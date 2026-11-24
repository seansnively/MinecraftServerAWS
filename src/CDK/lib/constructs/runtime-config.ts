import * as cdk from 'aws-cdk-lib/core';
import * as iam from 'aws-cdk-lib/aws-iam';
import * as secretsmanager from 'aws-cdk-lib/aws-secretsmanager';
import * as ssm from 'aws-cdk-lib/aws-ssm';
import * as cr from 'aws-cdk-lib/custom-resources';
import { Construct } from 'constructs';

/**
 * A plain-String SSM parameter whose value is written **once**, on first deploy.
 *
 * Later deploys never touch it, so changes made by the operator (`mc schedule edit`,
 * `mc players add`) or by the updater survive redeploys. If the parameter already
 * exists (e.g. the stack was deleted and recreated), the existing value is kept.
 * Deleting the stack leaves the parameter in place (same as RETAIN).
 */
export class SeededParameter extends Construct {
  public readonly parameterName: string;
  public readonly parameter: ssm.IStringParameter;
  /**
   * The seeding custom resource. Consumers that read the parameter at deploy time
   * (e.g. an ECS task definition secret) must `node.addDependency(param.seed)`.
   */
  public readonly seed: cr.AwsCustomResource;

  constructor(scope: Construct, id: string, props: { parameterName: string; seedValue: string; description: string }) {
    super(scope, id);
    if (props.seedValue.length === 0) {
      throw new Error(`SSM parameter ${props.parameterName} cannot be seeded with an empty value.`);
    }
    if (Buffer.byteLength(props.seedValue, 'utf8') > 4096) {
      throw new Error(`SSM parameter ${props.parameterName} seed exceeds the 4 KB standard-tier limit.`);
    }
    this.parameterName = props.parameterName;
    const arn = cdk.Stack.of(this).formatArn({
      service: 'ssm',
      resource: 'parameter',
      resourceName: props.parameterName.replace(/^\//, ''),
    });

    this.seed = new cr.AwsCustomResource(this, 'Seed', {
      onCreate: {
        service: 'SSM',
        action: 'PutParameter',
        parameters: {
          Name: props.parameterName,
          Value: props.seedValue,
          Type: 'String',
          Overwrite: false,
          Description: props.description,
        },
        physicalResourceId: cr.PhysicalResourceId.of(props.parameterName),
        ignoreErrorCodesMatching: 'ParameterAlreadyExists',
      },
      // No onUpdate/onDelete: seed once, never overwrite, never delete.
      policy: cr.AwsCustomResourcePolicy.fromStatements([
        new iam.PolicyStatement({ actions: ['ssm:PutParameter'], resources: [arn] }),
      ]),
      installLatestAwsSdk: false,
    });

    acknowledgeCustomResourceProvider(cdk.Stack.of(this));

    this.parameter = ssm.StringParameter.fromStringParameterAttributes(this, 'Param', {
      parameterName: props.parameterName,
      simpleName: false,
    });
  }
}

/** Construct id of the stack-level singleton Lambda that backs every `AwsCustomResource`. */
const AWS_CUSTOM_RESOURCE_SINGLETON_ID = 'AWS679f53fac002430cb0da5b7982bd2287';

/**
 * cdk-nag findings on the CDK-managed AwsCustomResource provider, which we don't control:
 * its runtime is chosen by aws-cdk-lib, and it uses the basic-execution managed policy for logs only.
 */
function acknowledgeCustomResourceProvider(stack: cdk.Stack): void {
  const provider = stack.node.tryFindChild(AWS_CUSTOM_RESOURCE_SINGLETON_ID);
  if (!provider) {
    return;
  }
  cdk.Validations.of(provider).acknowledge({
    id: 'AwsSolutions-L1',
    reason: 'Runtime of the aws-cdk-lib managed AwsCustomResource provider is set by the library and updated with it.',
  });
  cdk.Validations.of(provider).acknowledge({
    id: 'AwsSolutions-IAM4',
    reason: 'AWSLambdaBasicExecutionRole only grants CloudWatch Logs writes for the CDK-managed provider.',
  });
}

export interface RuntimeConfigProps {
  readonly serverName: string;
  readonly scheduleYaml: string;
  readonly players: string[];
  readonly ops: string[];
  readonly initialVersion: string;
}

/** SSM can't store empty strings, so an empty player list is stored as this sentinel. */
export const EMPTY_LIST = '-';

/** Player list as stored in SSM: `Alice,Bob`, or `-` for an empty list. (Shell-friendly: no JSON needed.) */
export function nameList(names: string[]): string {
  return names.length === 0 ? EMPTY_LIST : names.join(',');
}

/** SSM path prefix for one server's runtime settings. */
export function paramPrefix(serverName: string): string {
  return `/minecraft/${serverName}`;
}

/**
 * Settings that change **without a redeploy** (design section 3), plus the RCON secret.
 *
 * | Parameter      | Value format                                                  |
 * |----------------|---------------------------------------------------------------|
 * | schedule       | schedule YAML (see config/schedule.yaml)                     |
 * | whitelist      | comma-separated usernames, or `-` for nobody                  |
 * | ops            | comma-separated usernames, or `-` for nobody                  |
 * | version        | Minecraft release id, e.g. `26.3` (moved by the updater)     |
 * | hold-version   | `true` / `false`: freeze updates                              |
 * | restore-key    | `latest` or an S3 key to restore on next start                |
 * | active-world   | world id `<name>-<created version>`, e.g. `main-26.3`         |
 * | new-world      | `none` or `<world-id>\|<survival or creative>\|<seed>` from mc world new |
 * | snapshot-request | `none` or a request id; the running sidecar takes a manual snapshot |
 */
export class RuntimeConfig extends Construct {
  public readonly schedule: SeededParameter;
  public readonly whitelist: SeededParameter;
  public readonly ops: SeededParameter;
  public readonly version: SeededParameter;
  public readonly holdVersion: SeededParameter;
  public readonly restoreKey: SeededParameter;
  public readonly activeWorld: SeededParameter;
  public readonly snapshotRequest: SeededParameter;
  public readonly newWorld: SeededParameter;
  public readonly rconSecret: secretsmanager.Secret;

  constructor(scope: Construct, id: string, props: RuntimeConfigProps) {
    super(scope, id);
    const prefix = paramPrefix(props.serverName);
    const p = (pid: string, name: string, seedValue: string, description: string) =>
      new SeededParameter(this, pid, { parameterName: `${prefix}/${name}`, seedValue, description });

    this.schedule = p('Schedule', 'schedule', props.scheduleYaml, 'Server open hours (YAML, US Eastern). Edit with: mc schedule edit');
    this.whitelist = p('Whitelist', 'whitelist', nameList(props.players), 'Players allowed to join. Edit with: mc players add/remove');
    this.ops = p('Ops', 'ops', nameList(props.ops), 'Players with operator permissions. Edit with: mc players op/deop');
    this.version = p('Version', 'version', props.initialVersion, 'Pinned Minecraft version; moved by the pre-open updater');
    this.holdVersion = p('HoldVersion', 'hold-version', 'false', 'true = skip automatic updates. Edit with: mc version hold');
    this.restoreKey = p('RestoreKey', 'restore-key', 'latest', 'Snapshot to restore on next start (latest or an S3 key). Edit with: mc restore');
    this.activeWorld = p('ActiveWorld', 'active-world', `main-${props.initialVersion}`, 'World loaded on next start (<name>-<created version>). Edit with: mc world new/load');
    this.newWorld = p('NewWorld', 'new-world', 'none', 'Game mode and seed for a world that has not been generated yet');
    this.snapshotRequest = p('SnapshotRequest', 'snapshot-request', 'none', 'Set by mc world save; the running server takes a manual snapshot');

    this.rconSecret = new secretsmanager.Secret(this, 'RconPassword', {
      secretName: `minecraft/${props.serverName}/rcon`,
      description: `RCON password for Minecraft ${props.serverName} (localhost only; used by the backup sidecar)`,
      generateSecretString: { passwordLength: 32, excludePunctuation: true },
      removalPolicy: cdk.RemovalPolicy.RETAIN,
    });
    cdk.Validations.of(this.rconSecret).acknowledge({
      id: 'AwsSolutions-SMG4',
      reason: 'RCON is bound to localhost inside the task and never exposed; rotation would need a coordinated server restart.',
    });
  }

  /** All seeded parameters (for granting read access). */
  public get parameters(): SeededParameter[] {
    return [this.schedule, this.whitelist, this.ops, this.version, this.holdVersion, this.restoreKey, this.activeWorld, this.snapshotRequest, this.newWorld];
  }
}
