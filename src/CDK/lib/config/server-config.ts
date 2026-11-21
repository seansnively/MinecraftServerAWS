import * as fs from 'node:fs';
import { parse } from 'yaml';
import { z } from 'zod';

/**
 * Schema for `config/server.yaml`: the one deploy-time file the operator edits.
 * Runtime settings (schedule, players after first deploy, version) live in SSM
 * and are changed with the `mc` scripts, not here.
 */

/** Minecraft Java Edition usernames: 3-16 chars, letters, digits, underscore. */
const MinecraftUsername = z.string().regex(/^[A-Za-z0-9_]{3,16}$/, 'not a valid Minecraft Java username');

/** Lowercase, DNS-ish name used in resource names, SSM paths and S3 prefixes. */
const ServerName = z
  .string()
  .regex(/^[a-z][a-z0-9-]{1,30}[a-z0-9]$/, 'use 3-32 lowercase letters, digits or hyphens, starting with a letter');

export const ServerConfigSchema = z
  .object({
    serverName: ServerName,
    size: z.enum(['small', 'medium', 'large']).default('medium'),
    instanceType: z.string().optional(),
    motd: z.string().max(59).default('A Minecraft Server'),
    difficulty: z.enum(['peaceful', 'easy', 'normal', 'hard']).default('normal'),
    maxPlayers: z.number().int().min(1).max(100).default(10),
    players: z.array(MinecraftUsername).default([]),
    ops: z.array(MinecraftUsername).default([]),
    alerts: z
      .object({
        email: z.email().optional(),
        monthlyBudgetUsd: z.number().positive().default(15),
      })
      .default({ monthlyBudgetUsd: 15 }),
  })
  .strict()
  .superRefine((cfg, ctx) => {
    const players = new Set(cfg.players.map((p) => p.toLowerCase()));
    for (const op of cfg.ops) {
      if (!players.has(op.toLowerCase())) {
        ctx.addIssue({ code: 'custom', path: ['ops'], message: `op '${op}' must also be listed in players` });
      }
    }
  });

export type ServerConfig = z.infer<typeof ServerConfigSchema>;

/** Parse and validate YAML text. Throws an Error with a readable, multi-line message. */
export function parseServerConfig(yamlText: string): ServerConfig {
  const result = ServerConfigSchema.safeParse(parse(yamlText) ?? {});
  if (!result.success) {
    const lines = result.error.issues.map((i) => `  - ${i.path.join('.') || '(root)'}: ${i.message}`);
    throw new Error(`Invalid server config:\n${lines.join('\n')}`);
  }
  return result.data;
}

export function loadServerConfig(path: string): ServerConfig {
  return parseServerConfig(fs.readFileSync(path, 'utf8'));
}
