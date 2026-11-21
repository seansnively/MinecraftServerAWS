# Design: Minecraft Server on AWS (Phase 2)

Status: **DRAFT, for user review.** Inputs: `research.md` (analysis) and `decisions.md` (confirmed choices).
Region: us-east-1. Timezone: America/New_York. Edition: Java Edition, vanilla. Players: 6–8, ~4 h/week.

---

## 1. Architecture

```
                        Players (Minecraft Java client)
                                     │  TCP 25565 → Elastic IP (fixed address)
                                     ▼
┌──────────────────────────────── VPC (public subnets, 2 AZs, no NAT) ──────────────────────────────┐
│  Security group: inbound 25565/tcp only (optionally limited to a prefix list). RCON 25575 never   │
│  exposed.                                                                                         │
│                                                                                                   │
│  Auto Scaling group: min 0 / max 1, m8g.large on-demand, AL2023 ECS-optimized ARM, gp3 30 GB      │
│   └─ EC2 instance (exists only while the server is "on"); EIP attached at launch                  │
│       └─ ECS task (host network mode)                                                             │
│           ├─ ① restore   (Java 25, init container)   S3 → /data/world, then exits                 │
│           ├─ ② minecraft (itzg/minecraft-server, pinned tag)   depends on restore SUCCESS         │
│           └─ ③ backup    (Java 25 sidecar)            depends on minecraft HEALTHY                │
│                 every 15 min: RCON save-off → save-all flush → tar.gz → S3 → save-on              │
│                 on SIGTERM:   final shutdown snapshot after minecraft exits                       │
│                 every 1 min:  publish players-online / tick-time / backup-age metrics             │
└───────────────────────────────────────────────────────────────────────────────────────────────────┘

Control plane (runs without the server):
  SSM /minecraft/<name>/schedule  ──change event──▶ Reconciler Lambda ──▶ EventBridge Scheduler group
                                                                           ├─ T-20 min: Updater (Fargate task, Java)
                                                                           ├─ T-10 min: ECS service desiredCount=1
                                                                           └─ close:    ECS service desiredCount=0
  ASG launch lifecycle hook ──▶ EIP-attach Lambda ──▶ associate EIP, then complete the hook
  Operator: ./mc start|stop|status|players|schedule|backups|restore  (AWS CLI wrappers)
  SSM Automation runbooks "Minecraft-Start" / "Minecraft-Stop" (console button)
  S3 bucket (retained): worlds/<name>/{auto,shutdown,pre-update,manual}/ + LATEST.json
  CloudWatch: "Minecraft-Health" and "Minecraft-Costs" dashboards, alarms → SNS email; AWS Budget
```

### One knob

All start/stop paths set **only the ECS service `desiredCount` (0 or 1)**: the schedule, the scripts, the console runbook and Claude capabilities.

The capacity provider (managed scaling + managed termination protection) creates or terminates the instance in response. The instance cannot be terminated while the task is still running its final backup.

### Manual on/off (in addition to the schedule)

Every interface sets the same `desiredCount` knob:
- `./mc start` / `./mc stop` / `./mc status` (bash) and `mc.ps1 start|stop|status` (PowerShell)
- the console runbooks **Minecraft-Start** / **Minecraft-Stop** (click "Execute")
- the Claude capabilities

How manual control interacts with the schedule (the schedule only acts at its own times; it never "fights" you):

| Situation | Result |
|---|---|
| Manual start outside a window | Runs until a manual stop, or until the next scheduled close, whichever comes first. **No idle auto-stop** (decision 7); the 8 h alarm emails a reminder. |
| Manual stop during a window | Stays off until the next scheduled start. |
| Manual start during a window | No-op (already running). |
| `./mc start` while the server is stopping | The CLI waits for the stop (and final backup) to finish, then starts. |

`./mc start --update` runs the updater first: a version check plus a pre-update backup. A plain manual start uses the current pinned version.

### Start sequence (scheduled)

1. **T-20 min.** The updater checks Mojang's manifest. If a newer release exists, it copies `LATEST` to `pre-update/` and then bumps the SSM `version` parameter.
2. **T-10 min.** The service is set to desiredCount=1. The ASG scales 0→1, the lifecycle hook attaches the EIP, and the ECS agent registers. Then:
   1. `restore` pulls the latest snapshot.
   2. `minecraft` starts. It downloads the server jar if the version changed and upgrades the world.
   3. It reports healthy.
   4. `backup` starts.
3. **T.** Players connect to the Elastic IP.

The cold start (instance boot → healthy) is estimated at 3–6 min. The 10-minute lead is configurable and gets tuned after measuring.

### Stop sequence

1. desiredCount=0, and ECS stops the task.
2. `minecraft` gets SIGTERM, runs `stop` (which saves fully) and exits. It has a 120 s stop timeout.
3. `backup` gets SIGTERM, archives the quiescent world to `shutdown/`, updates `LATEST.json` and exits. It has a 300 s stop timeout.
4. The task stops. The capacity provider scales the ASG to 0 and the instance terminates. The EIP stays allocated to the account.

---

## 2. Repository layout

```
src/
  CDK/                         TypeScript CDK app (aws-cdk-lib v2)
    bin/minecraft.ts           app entry: reads config/server.yaml, creates MinecraftStack
    lib/
      minecraft-server.ts      L3 construct `MinecraftServer` (the reusable part)
      minecraft-stack.ts       Stack that instantiates the construct
      constructs/              network, compute, task, storage, scheduling, control, monitoring
      config/                  config schema + validation (zod), size presets
    test/                      Jest + aws-cdk-lib/assertions (+ cdk-nag)
    config/
      server.yaml              ← the one file the operator edits (deploy-time settings)
      schedule.yaml            ← seed for the schedule (edited later via `./mc schedule edit`)
  app/                         Java 25, Gradle (wrapper) multi-module
    common/                    RCON client, S3 snapshot store, config, metrics (EMF)
    sidecar/                   main: modes `restore`, `backup`, `update`  → one ARM64 image
    lambdas/                   reconciler (schedule YAML → Scheduler), eip-attach
  scripts/
    mc                         operator CLI (bash + AWS CLI): start/stop/status/players/...
claude/
  notes/                       research, decisions, design, tasks
  capabilities/                Claude skills for the operator (Phase 7)
docs/                          README, OPERATOR_GUIDE.md, DEVELOPER_GUIDE.md
```

---

## 3. Construct API (`MinecraftServerProps`)

```ts
new MinecraftServer(this, 'Server', {
  serverName: 'friends',                 // used in resource names, SSM paths, S3 prefix
  size: 'medium',                        // 'small' | 'medium' | 'large'  (see table)
  instanceType?: 'm8g.xlarge',           // optional override of the preset (ARM only)
  memoryOverride?: { containerMiB, heap }, // optional override of the preset
  minecraft: {
    imageTag: '2026.11.0-java25',        // pinned itzg build
    initialVersion: '26.3',              // seeds SSM; the updater moves it afterwards
    versionPolicy: 'auto',               // 'auto' | 'notify' | 'pinned'   (decision 5: auto)
    difficulty: 'normal', motd: '...', maxPlayers: 10, viewDistance: 10,
    serverProperties?: { ... },          // passthrough for anything else
  },
  players: { allow: ['Alice', 'Bob'], ops: ['Alice'] },   // seeds SSM (UUIDs resolved)
  schedule: './config/schedule.yaml',    // seeds SSM; never overwritten by later deploys
  backups: {
    intervalMinutes: 15, keepAuto: 4,          // requirement 7
    keepShutdownDays: 60, keepPreUpdateDays: 60, // decision 8
  },
  ipAllowList?: { enabled: false },      // decision 9: built, off at launch
  alerts: { email: 'TBD', monthlyBudgetUsd: 15 },
  dashboards: true,                      // decision 12
});
```

### Size presets (all ARM/Graviton, on-demand)

| Preset | Instance | vCPU / RAM | Container memory | JVM heap (`MEMORY`) | ~$/hr | Good for |
|---|---|---|---|---|---|---|
| small | m8g.medium | 1 / 4 GiB | 3.3 GiB | 2G | ~$0.045 | 1–4 players |
| **medium** (default) | **m8g.large** | 2 / 8 GiB | 6.8 GiB | 4G | ~$0.090 | **6–10 players** |
| large | m8g.xlarge | 4 / 16 GiB | 14 GiB | 10G | ~$0.180 | 10–20 players, big render distance |

Changing size means editing `server.yaml` and running `./mc deploy`. This takes a few minutes and is safe while the server is off. It is the **only** routine change that needs a deploy.

### What can change without a redeploy (SSM-backed)

| Setting | SSM parameter | How to change | Takes effect |
|---|---|---|---|
| Schedule | `/minecraft/<name>/schedule` | `./mc schedule edit` | ~1 min (reconciler) |
| Player allow list | `/minecraft/<name>/whitelist` | `./mc players add/remove <name>` | Immediately if running (RCON), and on the next start |
| Ops | `/minecraft/<name>/ops` | `./mc players op <name>` | Same as above |
| Minecraft version | `/minecraft/<name>/version` | The updater (or `./mc version pin <v>`) | Next start |
| Hold updates | `/minecraft/<name>/hold-version` | `./mc version hold on\|off` | Next update check |
| Restore target | `/minecraft/<name>/restore-key` | `./mc restore <snapshot>` | Next start (then cleared) |
| RCON password | Secrets Manager `minecraft/<name>/rcon` | generated, never shown | n/a |

---

## 4. Operator config files

### `config/server.yaml` (deploy-time)

```yaml
serverName: friends
size: medium            # small | medium | large
motd: "Friday night crew"
difficulty: normal      # peaceful | easy | normal | hard
players:                # Minecraft Java usernames. Only these people can join.
  - Alice
  - Bob
ops:                    # players allowed to use admin commands
  - Alice
alerts:
  email: you@example.com
  monthlyBudgetUsd: 15
```

### `config/schedule.yaml` (runtime, stored in SSM)

```yaml
# All times are US Eastern. Daylight saving is handled automatically.
# Use 24-hour time (19:00 = 7pm). Don't use times between 02:00 and 02:59.
timezone: America/New_York
start_early_minutes: 10     # server boots this long before the open time
weekly:
  friday:   ["19:00-23:00"]
  saturday: ["15:00-17:00"]
one_off:                    # extra sessions
  - date: 2026-12-26
    window: "12:00-20:00"
skip:                       # dates when the weekly schedule is cancelled
  - 2026-12-25
```

Validation rules (reconciler; also run locally by `./mc schedule check`):
- Times are `HH:MM`, 24-hour.
- No times from 02:00 to 02:59.
- A window whose close is at or before its open ends the next day.
- Windows must not overlap, and must not be shorter than 30 min.
- Weekdays are full English names.
- Dates are ISO `YYYY-MM-DD`.

If validation fails, the existing schedules are **left untouched** and an alert is emailed.

Each window produces three schedules: update (T-20), start (T-`start_early_minutes`) and stop (close).
- **One-offs** become `at()` schedules that delete themselves.
- **Skips** become one-off "stop" overrides plus a suppression of that day's updater/start.

The reconciler owns the whole schedule group: it deletes anything it didn't create.

---

## 5. Java application (`src/app`)

One Gradle multi-module build targeting Java 25 (toolchain). Dependencies:
- AWS SDK v2 BOM 2.59.7: s3, ssm, ecs, cloudwatch, secretsmanager, scheduler
- Commons Compress 1.28.0
- Jackson + jackson-dataformat-yaml
- SLF4J + logback (JSON)
- Test: JUnit 5, Mockito, AssertJ, Testcontainers (optional, needs Docker)

| Component | Responsibility | Key classes |
|---|---|---|
| `RconClient` | Hand-written RCON. Login, command, multi-packet replies (type-200 sentinel), timeouts, ISO-8859-1 decoding | `RconClient`, `RconPacket` |
| `SnapshotService` | Consistent snapshot: save-off → save-all flush → stream tar.gz + SHA-256 → S3 multipart → save-on (in `finally`) | `SnapshotService`, `WorldArchiver` |
| `SnapshotStore` | S3 key scheme, metadata (`mc-version`, `sha256`, `bytes`), `LATEST.json`, list/sort, retention (keep newest N, never prune after a suspicious shrink) | `SnapshotStore`, `RetentionPolicy` |
| `RestoreService` | Pick `RESTORE_KEY` or `LATEST.json`. Download with checksum, extract to staging (path-traversal safe), verify `level.dat`, atomic swap, fall back to the next-newest snapshot. Downgrade guard | `RestoreService` |
| `UpdateService` | Mojang manifest → `latest.release`, compare by `id`/`releaseTime`, check `javaVersion ≤ 25`, honor `hold-version`, S3 CopyObject to `pre-update/`, bump the SSM version, notify via SNS | `UpdateService`, `MojangClient` |
| `BackupLoop` | Scheduler loop (15 min, configurable). Skips when empty and unchanged. SIGTERM → final shutdown snapshot | `BackupLoop`, `ShutdownHook` |
| `MetricsPublisher` | Every minute, publish via EMF logs (free-ish): `PlayersOnline` (RCON `list`), `TickTimeMs` (RCON `tick query`), `LastBackupAgeSeconds`, `BackupSuccess/Failure`, `ServerUp` | `MetricsPublisher` |
| `ScheduleReconciler` (Lambda) | Parse + validate the schedule YAML → desired schedules → diff against the Scheduler group → apply | `ScheduleParser`, `ScheduleReconciler` |
| `EipAttacher` (Lambda) | On ASG launch lifecycle hook: associate the EIP with the instance, then complete the lifecycle action | `EipAttacher` |

S3 keys: `worlds/<name>/<reason>/<UTC yyyy-MM-ddTHH-mm-ssZ>_<mcVersion>.tar.gz`, where reason is `auto|shutdown|pre-update|manual`.

Retention:
- `auto/` keeps the newest 4, enforced in code after each successful upload.
- `shutdown/` and `pre-update/` expire after 60 days via S3 lifecycle rules. The code never deletes the object `LATEST.json` points to.
- `manual/` is kept forever.

---

## 6. Monitoring

### Dashboard "Minecraft-Health"

| Widget | Source |
|---|---|
| Server state (desired vs running tasks), instance in service | ECS / ASG metrics |
| Players online, tick time (ms/tick; 50 = healthy limit) | Sidecar custom metrics |
| Container CPU / memory | ECS Container Insights (or CloudWatch agent; cost-checked) |
| Last backup age, backups succeeded/failed | Sidecar custom metrics |
| Updater result, last version change | Updater custom metric + log query |
| Schedule invocations / failures | `AWS/Scheduler` metrics |
| Recent errors | Logs Insights widget over all container + Lambda logs |

Alarms (→ SNS email):
- Backup older than 30 min while the server is running.
- Task stopped unexpectedly or crash-looped.
- Scheduler target failures.
- Updater failed or skipped (Java too old).
- Server running for more than 8 h (cost backstop; alert only, decision 7).

### Dashboard "Minecraft-Costs"

| Widget | Source |
|---|---|
| Month-to-date estimated charges, total + by service | `AWS/Billing EstimatedCharges` (needs a one-time Billing setting) |
| Month-to-date by service, last 30 days daily | Custom widget Lambda → Cost Explorer (cached 6 h, ≈$0.01/call) |
| Server hours this month | Custom metric (from ServerUp) |
| Backup bucket size / object count | `AWS/S3` storage metrics (daily) |
| Budget status | Text widget + AWS Budget ($15/mo default, email at 80% / 100%) |

Every resource gets the tag `project=minecraft-server` (to activate as a cost allocation tag).

---

## 7. Security

- **Network.** Only 25565/tcp is open inbound, and RCON is localhost-only (host network mode). IMDSv2 is required. There is no SSH; ECS Exec / SSM Session Manager is used for break-glass access.
- **Minecraft.**
  - `online-mode=true`
  - whitelist enforced, in `SYNCHRONIZE` mode from SSM
  - `hide-online-players=true`
  - `broadcast-rcon-to-ops=false`
- **Secrets.** The RCON password is generated in Secrets Manager and injected as an ECS secret. The operator never sees it.
- **IAM.** Every role is least-privilege and scoped to specific ARNs. The task role is limited to the bucket prefix plus its own SSM params. An `MinecraftOperator` managed policy (start/stop/status, SSM params, read backups, read dashboards) can be attached to the operator's user or role. cdk-nag (AwsSolutions) runs in the unit tests.
- **Data.** The S3 bucket blocks public access, enforces TLS, uses SSE-S3 and versioning (7-day noncurrent expiry), and has removal policy RETAIN. The EIP and the SSM params are also RETAIN.

---

## 8. Deployment and testing workflow

Manual deploys only:
- `./mc deploy` runs `./gradlew build`, builds/pushes the ARM64 image (see open question A), then `cdk deploy`.
- First-time setup: `cdk bootstrap`, enable billing alerts, confirm the SNS email.

Testing:
- **CDK.** Jest assertion tests per sub-construct, plus a snapshot test and cdk-nag.
- **Java.** JUnit for RCON framing (fake server socket), the archive round-trip, retention, restore selection/fallback/downgrade guard, the schedule parser (DST, midnight, invalid input) and the update decision table.
- **End to end.** A manual checklist in the AWS account (Phase 5.6).

---

## 9. Resolved questions (2026-11-21)

- **A. Image build.** Docker via **Colima** (installed). CDK builds the Java ARM64 image as a `DockerImageAsset`, so `cdk deploy` does everything. Testcontainers integration tests are enabled.
- **B. Lambdas in Java 25.**
- **C. Operator scripts in both bash (`scripts/mc`) and PowerShell (`scripts/mc.ps1`)**, kept feature-identical, with a shared test checklist.
- **D. Mirror itzg into our own ECR.** A one-line Dockerfile `FROM itzg/minecraft-server:<pinned-tag>` built as a CDK `DockerImageAsset` (linux/arm64). The task pulls from ECR, never from Docker Hub.
- **E. First-deploy values** are collected at first deploy.

## 9a. (Original) open questions

**A. How the Java container image gets built.** Docker isn't installed. Options:
1. **Jib (recommended).** A Gradle plugin builds the ARM64 image and pushes it to ECR with no Docker installed. CDK references the ECR image by tag.
2. Install Docker Desktop, or Colima/Finch (free), and let CDK build the image as an asset (`cdk deploy` does everything). This also enables Testcontainers integration tests.

**B. Language for the two small Lambdas** (schedule reconciler, EIP attacher):
1. **Java 25 (recommended).** One language and toolchain; the schedule parser is shared with tests. Cold start is ~1–2 s, which is irrelevant here.
2. TypeScript, alongside the CDK code.

**C. The operator's computer.** The `./mc` script is bash, which works on Mac and Linux. Will the non-technical person use Windows? If so, I'll add PowerShell equivalents or lean on the console runbooks and Claude capabilities.

**D. Docker Hub pulls.** Each start pulls `itzg/minecraft-server` (~500 MB) from Docker Hub anonymously.
- That's fine at our volume, but anonymous pulls are rate-limited.
- Recommendation: mirror the pinned tag into our own ECR repo at deploy time (a few cents a month). This also speeds up cold start.
- OK?

**E. Values needed before the first deploy:**
- the schedule
- player usernames
- ops
- the alert email
- the server name / MOTD
