# Developer guide

<!-- guides-nav -->
> **Guides:** [Home](../README.md) · [Get the files](GET_THE_FILES.md) · [Getting started (Mac)](GETTING_STARTED.md) · [Windows: Command Prompt](WINDOWS_CMD.md) · [Windows: PowerShell](WINDOWS_POWERSHELL.md) · [Quick answers](QUICK_REFERENCE.md) · [Operator guide](OPERATOR_GUIDE.md) · [First deploy](FIRST_DEPLOY.md) · **Developer guide** · [Claude skills](../claude/capabilities/README.md)
<!-- /guides-nav -->

Background reading:
- `claude/notes/design.md`: the architecture; the authoritative description.
- `claude/notes/decisions.md`: why each choice was made.
- `claude/notes/research.md`: sources and numbers.

## Layout

```
src/CDK/                      TypeScript CDK (aws-cdk-lib 2.x, TS 7 typecheck, tsx runner, Jest 30 + swc)
  bin/minecraft.ts            app: loads config/server.yaml, one stack Minecraft-<server>, cdk-nag
  lib/minecraft-server.ts     MinecraftServer construct (props, wiring, outputs with fixed logical ids)
  lib/config/                 server.yaml schema (zod), size presets
  lib/constructs/             network, storage, runtime-config, images, compute, server-service,
                              alerts, updater, scheduling, monitoring, control, java-lambda-code
  assets/minecraft-image/     Dockerfile mirroring the pinned itzg image into ECR
  test/                       construct tests, cdk-nag gate, operator-script tests (fake AWS CLI)
src/app/                      Java 25, Gradle 9 (wrapper), buildSrc convention plugin, version catalog
  common/                     S3/SSM/SNS/ECS wrappers, RCON client, archiver, snapshot store, Mojang API
  common/src/testFixtures/    in-memory fakes shared by all modules' tests
  sidecar/                    container image: restore | backup | update   (Dockerfile is multi-stage)
  lambdas/                    schedule parser/planner/reconciler Lambda
scripts/                      mc (bash 3.2-compatible), mc.ps1 (PowerShell 5.1+), mc.cmd
```

## Build and test

```bash
# CDK + scripts
cd src/CDK
npm ci
npm test                      # ~170 tests: constructs, cdk-nag (AwsSolutions), mc/mc.ps1 behaviour
npx tsc                       # typecheck
npx cdk synth                 # also builds the Lambda jar (local Gradle if JDK 25, else Docker)

# Java
cd src/app
./gradlew build               # unit tests (~160), shaded jars
./gradlew integrationTest     # real itzg/minecraft-server in Docker via Testcontainers (Colima auto-detected)
```

- **JDK:** Java 25 (`JAVA_HOME=/opt/homebrew/opt/openjdk@25/...`). The Gradle toolchain pins 25, and the compiler runs with `-Werror -Xlint:all`.
- **PowerShell tests** run automatically when `pwsh` is installed: `brew install --cask powershell`.
- **Unit tests skip asset bundling** (`aws:cdk:bundling-stacks: []`, see `test/helpers.ts`), so `npm test` needs neither Docker nor Java.

## Key mechanisms (where to look)

| Concern | Code |
|---|---|
| Start/stop knob | ECS service `desiredCount` (`server-service.ts`); scheduler universal target `ecs:updateService` (`ScheduleReconciler.java`); runbooks (`control.ts`); scripts |
| Instance lifecycle | `compute.ts`: ASG 0..1, capacity provider with managed scaling + termination protection, explicit LaunchTemplate |
| Fixed IP | `compute.ts` `bootScript()`: user data associates the EIP before the ECS agent starts |
| Task layout | `server-service.ts`: host network; restore → minecraft (HEALTHY) → backup; stop timeouts 120/300 s |
| World storage | `storage.ts` (bucket, tag-based lifecycle), `SnapshotStore.java`, `SnapshotKey.java`, `WorldId.java` |
| Consistent snapshots | `BackupService.java`: save-off, save-all flush, sync, `WorldArchiver`, save-on; shutdown leaves saving off |
| Restore + downgrade guard | `RestoreCommand.java` |
| Updates | `updater.ts` (Fargate task) + `UpdateCommand.java` |
| Schedule | `ScheduleParser` → `SessionPlanner` (21-day rolling one-time `at()` schedules) → `ScheduleReconciler` |
| Live player sync / manual snapshots | `BackupService.syncPlayers()` / `handleSnapshotRequest()`, polled every minute from SSM |
| Metrics | `Metrics.java` (EMF to stdout, namespace `Minecraft`, dimension `Server`) |
| Dashboards / alarms / budget | `monitoring.ts` |
| Operator permissions | `control.ts` (a test derives the CLI calls from `scripts/mc` and checks the policy allows them) |

## Runtime settings (SSM `/minecraft/<server>/…`)

The parameters are seeded once by `SeededParameter` (custom resource, `Overwrite:false`). Later deploys never touch them.

| Name | Format | Written by |
|---|---|---|
| schedule | YAML | `mc schedule edit` |
| whitelist / ops | `Alice,Bob`, or `-` for none | `mc players …` |
| version | e.g. `26.3` | updater, `mc world new/load` |
| hold-version | `true`/`false` | `mc version hold`, `mc world load` |
| active-world | `<name>-<created version>` | `mc world new/load` |
| restore-key | `latest` or an S3 key | `mc restore`; reset by restore |
| new-world | `none` or `<world-id>\|<survival\|creative>\|<seed>`; copied to WORLD.json on first start | `mc world new` |
| snapshot-request | `none` or `<ts>\|<label>` | `mc world save`; reset by the sidecar |

## Changing things safely

- **Minecraft image tag:** bump `DEFAULT_ITZG_IMAGE_TAG` in `minecraft-server.ts` (dated tags only; `latest` is rejected) and `IMAGE_JAVA_VERSION` in `updater.ts` if the Java major changes. Run `./gradlew integrationTest` (update `RealServerIT.IMAGE`) before deploying.
- **New operator command:** add it to both `scripts/mc` and `scripts/mc.ps1`, add a case to `test/scripts/mc.test.ts` (both shells run it), and map any new AWS CLI call in `control.test.ts` (the policy test fails until you do).
- **New AWS resource:** cdk-nag runs in `npm test`. Fix the finding or acknowledge it with a reason via `cdk.Validations.of(construct).acknowledge({ id, reason })`.
- **Deploys** reset nothing the operator changed, but do deploy while the server is stopped: `mc deploy` enforces this.

## Conventions

- Java:
  - records and small interfaces with in-memory fakes; no mocking frameworks for our own types
  - SDK calls take request objects (mockable)
  - only the URL-connection HTTP client (no Netty/Apache)
- CDK:
  - each sub-construct gets its own test file
  - assertions check behaviour (permissions scoped, names fixed) rather than snapshotting whole templates
- Commits go directly to `main`. Deploys are manual (no CI/CD).
