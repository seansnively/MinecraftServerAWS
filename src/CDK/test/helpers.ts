import * as path from 'node:path';
import * as cdk from 'aws-cdk-lib/core';
import { Template } from 'aws-cdk-lib/assertions';
import { MinecraftServer, MinecraftServerProps } from '../lib/minecraft-server';

export const TEST_ENV = { account: '111111111111', region: 'us-east-1' };
export const SEED_SCHEDULE = path.join(__dirname, '..', 'config', 'schedule.yaml');

/** Skip asset bundling (Gradle/Docker) in unit tests; templates still reference the asset hash. */
export const NO_BUNDLING = { 'aws:cdk:bundling-stacks': [] as string[] };

export const BASE_PROPS: MinecraftServerProps = {
  serverName: 'friends',
  players: { allow: ['Alice', 'Bob'], ops: ['Alice'] },
  scheduleFile: SEED_SCHEDULE,
};

/** Builds a stack containing one MinecraftServer and returns its template. */
export function synthServer(overrides: Partial<MinecraftServerProps> = {}): {
  stack: cdk.Stack;
  server: MinecraftServer;
  template: Template;
} {
  const app = new cdk.App({ context: NO_BUNDLING });
  const stack = new cdk.Stack(app, 'TestStack', { env: TEST_ENV });
  const server = new MinecraftServer(stack, 'Server', { ...BASE_PROPS, ...overrides });
  return { stack, server, template: Template.fromStack(stack) };
}
