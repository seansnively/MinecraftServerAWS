import * as cdk from 'aws-cdk-lib/core';
import { Template } from 'aws-cdk-lib/assertions';
import { parseServerConfig } from '../lib/config/server-config';
import { MinecraftServer } from '../lib/minecraft-server';
import { MinecraftStack } from '../lib/minecraft-stack';
import { NO_BUNDLING } from './helpers';

function newStack(): cdk.Stack {
  return new cdk.Stack(new cdk.App({ context: NO_BUNDLING }), 'TestStack', { env: { account: '111111111111', region: 'us-east-1' } });
}

describe('MinecraftServer construct (scaffold)', () => {
  test('resolves defaults', () => {
    const server = new MinecraftServer(newStack(), 'Server', { serverName: 'friends', players: { allow: [] } });
    expect(server.size.instanceType).toBe('m8g.large');
    expect(server.backups).toEqual({ intervalMinutes: 15, keepAuto: 4, keepShutdownDays: 60, keepPreUpdateDays: 60 });
    expect(server.minecraft.versionPolicy).toBe('auto');
  });

  test.each([
    ['bad name', { serverName: 'Bad Name', players: { allow: [] } }, /serverName/],
    ['interval too short', { serverName: 'friends', players: { allow: [] }, backups: { intervalMinutes: 1 } }, /intervalMinutes/],
    ['keepAuto zero', { serverName: 'friends', players: { allow: [] }, backups: { keepAuto: 0 } }, /keepAuto/],
    ['op not allowed', { serverName: 'friends', players: { allow: ['Alice'], ops: ['Bob'] } }, /op 'Bob'/],
    ['x86 instance', { serverName: 'friends', players: { allow: [] }, instanceType: 'm7i.large' }, /ARM/],
  ])('rejects %s', (_name, props, message) => {
    expect(() => new MinecraftServer(newStack(), 'Server', props)).toThrow(message);
  });

  test('stack synthesizes', () => {
    const app = new cdk.App({ context: NO_BUNDLING });
    const stack = new MinecraftStack(app, 'Minecraft-friends', {
      config: parseServerConfig('serverName: friends\n'),
      env: { account: '111111111111', region: 'us-east-1' },
    });
    expect(() => Template.fromStack(stack)).not.toThrow();
  });

  test('view and simulation distance from server.yaml reach the Minecraft container', () => {
    const app = new cdk.App({ context: NO_BUNDLING });
    const stack = new MinecraftStack(app, 'Minecraft-friends', {
      config: parseServerConfig('serverName: friends\nviewDistance: 32\nsimulationDistance: 12\n'),
      env: { account: '111111111111', region: 'us-east-1' },
    });
    const defs = Template.fromStack(stack).findResources('AWS::ECS::TaskDefinition');
    const env = Object.values(defs)
      .flatMap((d) => d.Properties.ContainerDefinitions as Array<{ Name: string; Environment?: Array<{ Name: string; Value: string }> }>)
      .find((c) => c.Name === 'minecraft')!.Environment!;
    expect(env).toEqual(expect.arrayContaining([
      { Name: 'VIEW_DISTANCE', Value: '32' },
      { Name: 'SIMULATION_DISTANCE', Value: '12' },
    ]));
  });
});
