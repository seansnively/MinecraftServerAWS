import * as fs from 'node:fs';
import * as cdk from 'aws-cdk-lib/core';
import { Match, Template } from 'aws-cdk-lib/assertions';
import { SeededParameter } from '../../lib/constructs/runtime-config';
import { EMPTY_SCHEDULE_YAML } from '../../lib/minecraft-server';
import { NO_BUNDLING, SEED_SCHEDULE, synthServer, TEST_ENV } from '../helpers';

/** Returns { parameterName: PutParameter call } for every seeded parameter in the template. */
function seededParams(template: Template): Record<string, Record<string, unknown>> {
  const out: Record<string, Record<string, unknown>> = {};
  for (const res of Object.values(template.findResources('Custom::AWS'))) {
    const create = JSON.parse(joinIfNeeded(res.Properties.Create));
    if (create.action === 'PutParameter') {
      out[create.parameters.Name] = create;
    }
  }
  return out;
}

/** `Create` is a JSON string, or Fn::Join when it contains tokens. Tests only use literal values. */
function joinIfNeeded(value: unknown): string {
  if (typeof value === 'string') return value;
  const join = (value as { 'Fn::Join': [string, unknown[]] })['Fn::Join'];
  return join[1].map((part) => (typeof part === 'string' ? part : '')).join(join[0]);
}

describe('RuntimeConfig', () => {
  const { template } = synthServer();
  const params = seededParams(template);

  test('seeds all nine runtime parameters under /minecraft/<server>/', () => {
    expect(Object.keys(params).sort()).toEqual([
      '/minecraft/friends/active-world',
      '/minecraft/friends/hold-version',
      '/minecraft/friends/new-world',
      '/minecraft/friends/ops',
      '/minecraft/friends/restore-key',
      '/minecraft/friends/schedule',
      '/minecraft/friends/snapshot-request',
      '/minecraft/friends/version',
      '/minecraft/friends/whitelist',
    ]);
  });

  test('seed values', () => {
    const value = (name: string) => (params[`/minecraft/friends/${name}`].parameters as { Value: string }).Value;

    expect(value('schedule')).toBe(fs.readFileSync(SEED_SCHEDULE, 'utf8'));
    expect(value('whitelist')).toBe('Alice,Bob');
    expect(value('ops')).toBe('Alice');
    expect(value('version')).toBe('26.3');
    expect(value('hold-version')).toBe('false');
    expect(value('restore-key')).toBe('latest');
    expect(value('active-world')).toBe('main-26.3');
    expect(value('snapshot-request')).toBe('none');
  });

  test('parameters are written once and never overwritten or deleted', () => {
    for (const call of Object.values(params)) {
      expect((call.parameters as { Overwrite: boolean }).Overwrite).toBe(false);
      expect(call.ignoreErrorCodesMatching).toBe('ParameterAlreadyExists');
    }
    for (const res of Object.values(template.findResources('Custom::AWS'))) {
      expect(res.Properties.Update).toBeUndefined();
      expect(res.Properties.Delete).toBeUndefined();
    }
  });

  test('seed Lambda may only PutParameter on this server\'s parameters', () => {
    const seedPolicies = Object.entries(template.findResources('AWS::IAM::Policy'))
      .filter(([logicalId]) => logicalId.includes('SeedCustomResourcePolicy'));
    const statements = seedPolicies
      .flatMap(([, p]) => p.Properties.PolicyDocument.Statement as Array<{ Action: unknown; Resource: unknown }>);

    expect(statements).toHaveLength(9);
    for (const s of statements) {
      expect(s.Resource).not.toBe('*');
      expect(JSON.stringify(s.Resource)).toMatch(/:parameter\/minecraft\/friends\/[a-z-]+"/);
    }
  });

  test('RCON password is a generated, retained secret', () => {
    template.hasResource('AWS::SecretsManager::Secret', {
      Properties: {
        Name: 'minecraft/friends/rcon',
        GenerateSecretString: { PasswordLength: 32, ExcludePunctuation: true },
      },
      DeletionPolicy: 'Retain',
    });
  });

  test('empty player lists are stored as "-" (SSM rejects empty strings)', () => {
    const p = seededParams(synthServer({ players: { allow: [], ops: [] } }).template);
    expect((p['/minecraft/friends/whitelist'].parameters as { Value: string }).Value).toBe('-');
    expect((p['/minecraft/friends/ops'].parameters as { Value: string }).Value).toBe('-');
  });

  test('defaults to an empty (manual-only) schedule when no file is given', () => {
    const p = seededParams(synthServer({ scheduleFile: undefined }).template);
    expect((p['/minecraft/friends/schedule'].parameters as { Value: string }).Value).toBe(EMPTY_SCHEDULE_YAML);
  });

  test('rejects a schedule file in the wrong timezone', () => {
    const tmp = `${fs.mkdtempSync('/tmp/mc-')}/schedule.yaml`;
    fs.writeFileSync(tmp, 'timezone: UTC\nweekly: {}\n');
    expect(() => synthServer({ scheduleFile: tmp })).toThrow(/America\/New_York/);
  });

  test('SeededParameter rejects empty and oversized values', () => {
    const stack = new cdk.Stack(new cdk.App({ context: NO_BUNDLING }), 'S', { env: TEST_ENV });
    expect(() => new SeededParameter(stack, 'A', { parameterName: '/x/a', seedValue: '', description: '' })).toThrow(/empty/);
    expect(() => new SeededParameter(stack, 'B', { parameterName: '/x/b', seedValue: 'x'.repeat(4097), description: '' })).toThrow(/4 KB/);
  });
});
