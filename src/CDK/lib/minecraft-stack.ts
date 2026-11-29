import * as path from 'node:path';
import * as cdk from 'aws-cdk-lib/core';
import { Construct } from 'constructs';
import { ServerConfig } from './config/server-config';
import { MinecraftServer } from './minecraft-server';

export interface MinecraftStackProps extends cdk.StackProps {
  readonly config: ServerConfig;
  /** Directory holding schedule.yaml. @default <app>/config */
  readonly configDir?: string;
}

/** Single stack (decision 17); stateful resources inside use RemovalPolicy.RETAIN. */
export class MinecraftStack extends cdk.Stack {
  public readonly server: MinecraftServer;

  constructor(scope: Construct, id: string, props: MinecraftStackProps) {
    super(scope, id, props);
    const { config } = props;
    const configDir = props.configDir ?? path.join(__dirname, '..', 'config');

    this.server = new MinecraftServer(this, 'Server', {
      serverName: config.serverName,
      size: config.size,
      instanceType: config.instanceType,
      minecraft: {
        difficulty: config.difficulty,
        motd: config.motd,
        maxPlayers: config.maxPlayers,
        serverProperties: {
          'view-distance': `${config.viewDistance}`,
          'simulation-distance': `${config.simulationDistance}`,
        },
      },
      players: { allow: config.players, ops: config.ops },
      scheduleFile: path.join(configDir, 'schedule.yaml'),
      alerts: config.alerts,
    });
  }
}
