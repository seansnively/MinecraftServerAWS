# Minecraft Server CDK app

TypeScript CDK app + `MinecraftServer` construct. Design: `../../claude/notes/design.md`.

| Path | What |
|---|---|
| `bin/minecraft.ts` | App entry: loads `config/server.yaml`, creates the stack, runs cdk-nag |
| `lib/minecraft-server.ts` | The reusable L3 construct |
| `lib/minecraft-stack.ts` | Single stack (stateful resources RETAIN) |
| `lib/config/` | `server.yaml` schema (zod) and size presets |
| `config/server.yaml` | Operator's deploy-time settings |
| `config/schedule.yaml` | Seed schedule (copied to SSM on first deploy) |
| `test/` | Jest unit tests (`aws-cdk-lib/assertions`) |

```bash
npm ci
npm test          # unit tests
npm run build     # type-check (tsc, no emit)
npx cdk synth     # synthesize; cdk-nag report in cdk.out/validation-report.json
```
