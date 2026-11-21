import * as cdk from 'aws-cdk-lib/core';
import { Construct } from 'constructs';
import { resolveSize, ServerSize, SizePreset } from './config/sizes';

/** Pinned itzg/minecraft-server build (mirrored into our ECR at deploy time). */
export const DEFAULT_ITZG_IMAGE_TAG = '2026.11.0-java25';
/** Version the world starts on; the updater moves it afterwards via SSM. */
export const DEFAULT_INITIAL_VERSION = '26.3';

export type VersionPolicy = 'auto' | 'notify' | 'pinned';
export type Difficulty = 'peaceful' | 'easy' | 'normal' | 'hard';

export interface MinecraftSettings {
  /** itzg/minecraft-server image tag. @default DEFAULT_ITZG_IMAGE_TAG */
  readonly imageTag?: string;
  /** Minecraft version used to seed SSM on first deploy. @default DEFAULT_INITIAL_VERSION */
  readonly initialVersion?: string;
  /** How new releases are handled before scheduled opens. @default 'auto' */
  readonly versionPolicy?: VersionPolicy;
  readonly difficulty?: Difficulty;
  readonly motd?: string;
  readonly maxPlayers?: number;
  /** Extra server.properties values passed through to the image. */
  readonly serverProperties?: Record<string, string>;
}

export interface PlayerSettings {
  /** Java Edition usernames allowed to join (seeds SSM; resolved to UUIDs). */
  readonly allow: string[];
  /** Subset of `allow` that get operator permissions. */
  readonly ops?: string[];
}

export interface BackupSettings {
  /** @default 15 */
  readonly intervalMinutes?: number;
  /** Number of `auto/` snapshots kept. @default 4 */
  readonly keepAuto?: number;
  /** @default 60 */
  readonly keepShutdownDays?: number;
  /** @default 60 */
  readonly keepPreUpdateDays?: number;
}

export interface AlertSettings {
  readonly email?: string;
  /** @default 15 */
  readonly monthlyBudgetUsd?: number;
}

export interface MinecraftServerProps {
  /** Lowercase name used in resource names, SSM paths and S3 prefixes. */
  readonly serverName: string;
  /** @default 'medium' */
  readonly size?: ServerSize;
  /** Optional ARM instance type overriding the preset. */
  readonly instanceType?: string;
  readonly minecraft?: MinecraftSettings;
  readonly players: PlayerSettings;
  /** Path to the seed schedule YAML (copied into SSM on first deploy only). */
  readonly scheduleFile?: string;
  readonly backups?: BackupSettings;
  /** Self-register IP allow list (decision 9: built, off by default). */
  readonly ipAllowList?: { readonly enabled: boolean };
  readonly alerts?: AlertSettings;
  /** Create the Health and Costs dashboards. @default true */
  readonly dashboards?: boolean;
}

/**
 * A scheduled, allow-listed, auto-updating vanilla Minecraft Java server on ECS (EC2, ARM),
 * with a fixed Elastic IP and S3 world snapshots.
 *
 * Scaffold only: sub-constructs (network, storage, compute, task, scheduling,
 * control, monitoring) are added in Phase 3. See claude/notes/design.md.
 */
export class MinecraftServer extends Construct {
  public readonly serverName: string;
  public readonly size: SizePreset;
  public readonly backups: Required<BackupSettings>;
  public readonly minecraft: Required<Pick<MinecraftSettings, 'imageTag' | 'initialVersion' | 'versionPolicy'>>;

  constructor(scope: Construct, id: string, props: MinecraftServerProps) {
    super(scope, id);
    validateProps(props);

    this.serverName = props.serverName;
    this.size = resolveSize(props.size, { instanceType: props.instanceType });
    this.backups = {
      intervalMinutes: props.backups?.intervalMinutes ?? 15,
      keepAuto: props.backups?.keepAuto ?? 4,
      keepShutdownDays: props.backups?.keepShutdownDays ?? 60,
      keepPreUpdateDays: props.backups?.keepPreUpdateDays ?? 60,
    };
    this.minecraft = {
      imageTag: props.minecraft?.imageTag ?? DEFAULT_ITZG_IMAGE_TAG,
      initialVersion: props.minecraft?.initialVersion ?? DEFAULT_INITIAL_VERSION,
      versionPolicy: props.minecraft?.versionPolicy ?? 'auto',
    };

    cdk.Tags.of(this).add('project', 'minecraft-server');
    cdk.Tags.of(this).add('minecraft:server', props.serverName);
  }
}

function validateProps(props: MinecraftServerProps): void {
  if (!/^[a-z][a-z0-9-]{1,30}[a-z0-9]$/.test(props.serverName)) {
    throw new Error(`serverName '${props.serverName}' must be 3-32 lowercase letters, digits or hyphens.`);
  }
  const b = props.backups ?? {};
  if (b.intervalMinutes !== undefined && (b.intervalMinutes < 5 || b.intervalMinutes > 60)) {
    throw new Error('backups.intervalMinutes must be between 5 and 60.');
  }
  if (b.keepAuto !== undefined && b.keepAuto < 1) {
    throw new Error('backups.keepAuto must be at least 1.');
  }
  const allow = new Set(props.players.allow.map((p) => p.toLowerCase()));
  for (const op of props.players.ops ?? []) {
    if (!allow.has(op.toLowerCase())) {
      throw new Error(`op '${op}' must also be in players.allow.`);
    }
  }
}
