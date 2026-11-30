import { spawnSync } from 'node:child_process';
import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';

export const REPO = path.join(__dirname, '..', '..', '..', '..');
export const FAKE_AWS = path.join(__dirname, 'fakes', 'fake-aws.mjs');
export const FAKE_CURL = path.join(__dirname, 'fakes', 'fake-curl.mjs');

export interface FakeState {
  outputs?: Record<string, string>;
  params?: Record<string, string>;
  service?: { desired: number; running: number; pending: number };
  health?: string;
  s3?: Record<string, string>;
  tags?: Record<string, string>;
  calls?: Array<{ service: string; op: string; rest: string[]; opts: Record<string, string | boolean> }>;
  noStack?: boolean;
  stacks?: string[];
  stoppingPolls?: number;
  stopping?: number;
  shutdownSavePending?: boolean;
  noShutdownSave?: boolean;
  ips?: string[][];
  logEvents?: string[];
  updaterNewVersion?: string;
  updaterExitCode?: number;
  lastValidate?: string;
  lastSnapshotRequest?: string;
  ignoreSnapshotRequests?: boolean;
}

export const OUTPUTS = {
  ServerAddress: '3.3.3.3:25565',
  BackupBucketName: 'mc-backups',
  ClusterName: 'mc-cluster',
  ServiceName: 'mc-service',
  AllowedIpsListId: 'pl-1',
  LogGroupName: '/minecraft/friends',
  ScheduleFunctionName: 'mc-reconciler',
  UpdaterTaskDefinitionArn: 'arn:aws:ecs:us-east-1:111111111111:task-definition/updater:1',
  UpdaterSecurityGroupId: 'sg-1',
  PublicSubnetIds: 'subnet-a,subnet-b',
  AlertTopicArn: 'arn:aws:sns:us-east-1:111111111111:alerts',
};

export function defaultParams(): Record<string, string> {
  const p = (n: string) => `/minecraft/friends/${n}`;
  return {
    [p('schedule')]: 'timezone: America/New_York\nweekly:\n  friday: ["19:00-23:00"]\n',
    [p('whitelist')]: 'Alice,Bob',
    [p('ops')]: 'Alice',
    [p('version')]: '26.3',
    [p('hold-version')]: 'false',
    [p('restore-key')]: 'latest',
    [p('active-world')]: 'main-26.3',
    [p('snapshot-request')]: 'none',
  };
}

export interface RunResult {
  code: number;
  stdout: string;
  stderr: string;
  state: FakeState;
}

/** Runs an operator script (bash `mc` or `pwsh mc.ps1`) against the fake AWS CLI. */
export function runScript(
  shell: 'bash' | 'pwsh',
  args: string[],
  initial: FakeState = {},
  opts: { input?: string; env?: Record<string, string> } = {},
): RunResult {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mc-test-'));
  const stateFile = path.join(dir, 'state.json');
  const state: FakeState = {
    outputs: OUTPUTS,
    params: defaultParams(),
    service: { desired: 0, running: 0, pending: 0 },
    s3: {},
    ...initial,
  };
  fs.writeFileSync(stateFile, JSON.stringify(state));
  const script = shell === 'bash'
    ? ['bash', [path.join(REPO, 'scripts', 'mc'), ...args]] as const
    : ['pwsh', ['-NoProfile', '-NonInteractive', '-File', path.join(REPO, 'scripts', 'mc.ps1'), ...args]] as const;
  const result = spawnSync(script[0], [...script[1]], {
    input: opts.input ?? '',
    encoding: 'utf8',
    env: {
      ...process.env,
      MC_AWS_CLI: FAKE_AWS,
      MC_CURL: FAKE_CURL,
      MC_CONFIG: path.join(dir, 'config'),
      MC_SERVER: 'friends',
      MC_POLL_SECONDS: '0',
      FAKE_AWS_STATE: stateFile,
      ...opts.env,
    },
    timeout: 60_000,
  });
  return {
    code: result.status ?? -1,
    stdout: result.stdout,
    stderr: result.stderr,
    state: JSON.parse(fs.readFileSync(stateFile, 'utf8')),
  };
}

export function hasPwsh(): boolean {
  return spawnSync('pwsh', ['-Version'], { encoding: 'utf8' }).status === 0;
}

/** A WORLD.json as the Java sidecar writes it (pretty-printed, flat). */
export function worldJson(createdVersion: string, lastVersion: string, lastPlayedAt: string | null = '2026-11-20T23:00:00Z', gameMode = 'survival', seed: string | null = null): string {
  return JSON.stringify({ createdVersion, lastVersion, lastPlayedAt, holdVersion: false, gameMode, seed }, null, 2);
}
