#!/usr/bin/env node
import * as path from 'node:path';
import * as cdk from 'aws-cdk-lib/core';
import { AwsSolutionsChecks } from 'cdk-nag';
import { loadServerConfig } from '../lib/config/server-config';
import { MinecraftStack } from '../lib/minecraft-stack';

const app = new cdk.App();
const configDir = app.node.tryGetContext('configDir') ?? path.join(__dirname, '..', 'config');
const config = loadServerConfig(path.join(configDir, 'server.yaml'));

new MinecraftStack(app, `Minecraft-${config.serverName}`, {
  config,
  configDir,
  env: { account: process.env.CDK_DEFAULT_ACCOUNT, region: 'us-east-1' },
  description: `Minecraft server '${config.serverName}' (ECS on EC2, ARM, Elastic IP, S3 snapshots)`,
});

// Security/best-practice checks on every synth (report in cdk.out/validation-report.json).
// Acknowledge intentional exceptions with Validations.of(construct).acknowledge({ id, reason }).
cdk.Validations.of(app).addPlugins(new AwsSolutionsChecks(app, { verbose: true }));
