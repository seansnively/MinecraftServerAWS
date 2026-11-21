import { Match, Template } from 'aws-cdk-lib/assertions';
import { synthServer } from '../helpers';

type Container = Record<string, any>;

function containers(template: Template): Record<string, Container> {
  const td = Object.values(template.findResources('AWS::ECS::TaskDefinition'))[0];
  return Object.fromEntries((td.Properties.ContainerDefinitions as Container[]).map((c) => [c.Name, c]));
}

function env(c: Container): Record<string, string> {
  return Object.fromEntries((c.Environment ?? []).map((e: { Name: string; Value: string }) => [e.Name, e.Value]));
}

describe('ServerService', () => {
  const { template } = synthServer();
  const c = containers(template);

  test('task uses host networking and a host data volume', () => {
    template.hasResourceProperties('AWS::ECS::TaskDefinition', {
      NetworkMode: 'host',
      RequiresCompatibilities: ['EC2'],
      Volumes: [{ Name: 'data', Host: { SourcePath: '/var/lib/minecraft' } }],
    });
  });

  test('three containers, all mounting /data', () => {
    expect(Object.keys(c).sort()).toEqual(['backup', 'minecraft', 'restore']);
    for (const container of Object.values(c)) {
      expect(container.MountPoints).toEqual([{ ContainerPath: '/data', ReadOnly: false, SourceVolume: 'data' }]);
    }
  });

  test('start order: restore SUCCESS -> minecraft HEALTHY -> backup (so backup stops first)', () => {
    expect(c.restore.Essential).toBe(false);
    expect(c.restore.Command).toEqual(['restore']);
    expect(c.minecraft.Essential).toBe(true);
    expect(c.minecraft.DependsOn).toEqual([{ ContainerName: 'restore', Condition: 'SUCCESS' }]);
    expect(c.backup.Essential).toBe(false);
    expect(c.backup.Command).toEqual(['backup']);
    expect(c.backup.DependsOn).toEqual([{ ContainerName: 'minecraft', Condition: 'HEALTHY' }]);
  });

  test('stop timeouts leave room for the final snapshot', () => {
    expect(c.minecraft.StopTimeout).toBe(120);
    expect(c.backup.StopTimeout).toBe(300);
  });

  test('minecraft: only the game port is mapped, RCON stays on localhost', () => {
    expect(c.minecraft.PortMappings).toEqual([{ ContainerPort: 25565, HostPort: 25565, Protocol: 'tcp' }]);
    for (const container of Object.values(c)) {
      expect(JSON.stringify(container.PortMappings ?? [])).not.toContain('25575');
    }
  });

  test('minecraft environment: vanilla, enforced whitelist from files, no autostop, preset heap', () => {
    const e = env(c.minecraft);
    expect(e).toMatchObject({
      EULA: 'TRUE', TYPE: 'VANILLA', MEMORY: '4G', ONLINE_MODE: 'TRUE',
      ENABLE_WHITELIST: 'TRUE', ENFORCE_WHITELIST: 'TRUE', ENABLE_RCON: 'true', RCON_PORT: '25575',
      ENABLE_AUTOSTOP: 'FALSE', HIDE_ONLINE_PLAYERS: 'true', BROADCAST_RCON_TO_OPS: 'false',
      DIFFICULTY: 'normal', MAX_PLAYERS: '10',
    });
    // Rendered by the restore container from SSM; env-based lists would bypass UUIDs and removal.
    expect(e.WHITELIST).toBeUndefined();
    expect(e.OPS).toBeUndefined();
    expect(e.VERSION).toBeUndefined();
  });

  test('VERSION comes from SSM and RCON_PASSWORD from Secrets Manager (resolved at task launch)', () => {
    const secrets = Object.fromEntries(c.minecraft.Secrets.map((s: { Name: string; ValueFrom: unknown }) => [s.Name, JSON.stringify(s.ValueFrom)]));
    expect(secrets.VERSION).toContain(':parameter/minecraft/friends/version');
    expect(secrets.RCON_PASSWORD).toMatch(/RconPassword/);
    expect(c.backup.Secrets.map((s: { Name: string }) => s.Name)).toEqual(['RCON_PASSWORD']);
  });

  test('health check uses mc-health with a 5-minute start period', () => {
    expect(c.minecraft.HealthCheck).toEqual({
      Command: ['CMD', 'mc-health'], Interval: 30, Timeout: 10, Retries: 3, StartPeriod: 300,
    });
  });

  test('sidecars get the server/bucket/SSM settings they need', () => {
    for (const name of ['restore', 'backup']) {
      expect(env(c[name])).toMatchObject({
        SERVER_NAME: 'friends', PARAM_PREFIX: '/minecraft/friends', DATA_DIR: '/data',
        RCON_HOST: '127.0.0.1', RCON_PORT: '25575', BACKUP_INTERVAL_MINUTES: '15', KEEP_AUTO: '4', AWS_REGION: 'us-east-1',
      });
    }
  });

  test('restore/backup know their own cluster, service and alert topic', () => {
    for (const name of ['restore', 'backup']) {
      expect(env(c[name])).toMatchObject({ CLUSTER_NAME: 'minecraft-friends', SERVICE_NAME: 'minecraft-friends' });
      expect(env(c[name]).ALERT_TOPIC_ARN).toBeDefined();
    }
    template.hasResourceProperties('AWS::ECS::Cluster', { ClusterName: 'minecraft-friends' });
    template.hasResourceProperties('AWS::ECS::Service', { ServiceName: 'minecraft-friends' });
  });

  test('task role may turn off only its own service, and publish alerts', () => {
    const statements = Object.entries(template.findResources('AWS::IAM::Policy'))
      .filter(([id]) => id.startsWith('ServerTaskRole'))
      .flatMap(([, p]) => p.Properties.PolicyDocument.Statement as Array<Record<string, unknown>>);
    const ecsStmt = statements.find((s) => s.Action === 'ecs:UpdateService')!;
    expect(JSON.stringify(ecsStmt.Resource)).toContain(':service/minecraft-friends/minecraft-friends');
    expect(statements.some((s) => s.Action === 'sns:Publish')).toBe(true);
  });

  test('memory reservations fit the preset instance (m8g.large ≈ 7.6 GiB registered)', () => {
    const reserved = Object.values(c).reduce((sum, x) => sum + (x.MemoryReservation ?? x.Memory ?? 0), 0);
    expect(c.minecraft.Memory).toBe(6656);
    expect(reserved).toBeLessThanOrEqual(7300);
  });

  test('task definition waits for the seeded SSM parameters', () => {
    const td = Object.values(template.findResources('AWS::ECS::TaskDefinition'))[0];
    expect((td.DependsOn as string[]).filter((d) => d.includes('Seed')).length).toBeGreaterThanOrEqual(8);
  });

  test('service: starts at 0, never two tasks at once, on the capacity provider, with ECS Exec', () => {
    template.hasResourceProperties('AWS::ECS::Service', {
      DesiredCount: 0,
      DeploymentConfiguration: Match.objectLike({ MinimumHealthyPercent: 0, MaximumPercent: 100 }),
      CapacityProviderStrategy: [Match.objectLike({ Weight: 1 })],
      EnableExecuteCommand: true,
    });
  });

  test('task role: S3 limited to this server prefix, SSM limited to this server path', () => {
    const statements = Object.entries(template.findResources('AWS::IAM::Policy'))
      .filter(([id]) => id.includes('TaskRole'))
      .flatMap(([, p]) => p.Properties.PolicyDocument.Statement as Array<Record<string, unknown>>);
    const text = JSON.stringify(statements);

    expect(text).toContain('/worlds/friends/*');
    expect(text).toContain('"s3:prefix":["worlds/friends/*"]');
    expect(text).toContain(':parameter/minecraft/friends/*');
    expect(text).not.toMatch(/"s3:\*"/);
    const put = statements.find((s) => s.Action === 'ssm:PutParameter');
    expect(JSON.stringify(put?.Resource)).toMatch(/restore-key.*snapshot-request/);
  });

  test('logs go to one retained-for-30-days group', () => {
    template.hasResourceProperties('AWS::Logs::LogGroup', { LogGroupName: '/minecraft/friends', RetentionInDays: 30 });
  });

  test('large preset raises heap and container memory', () => {
    const big = containers(synthServer({ size: 'large' }).template);
    expect(env(big.minecraft).MEMORY).toBe('10G');
    expect(big.minecraft.Memory).toBe(14336);
  });

  test('serverProperties pass through as itzg env vars', () => {
    const custom = containers(synthServer({ minecraft: { serverProperties: { 'view-distance': '12', pvp: 'false' } } }).template);
    expect(env(custom.minecraft)).toMatchObject({ VIEW_DISTANCE: '12', PVP: 'false' });
  });
});
