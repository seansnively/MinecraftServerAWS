# Minecraft Server on AWS: Master Task List

Status key: `[ ]` todo · `[~]` in progress · `[x]` done · `[?]` blocked/needs decision

Layout:
- `src/CDK/`: TypeScript CDK app and construct, with Jest tests
- `src/` (Java module, name TBD): backup/restore and update application code, with JUnit tests
- `claude/notes/`: my working notes, research, and decisions
- `claude/capabilities/`: Claude skills/capabilities for the non-technical operator

---

## Requirements (as given)
1. Minecraft server runs on **ECS**.
2. **Schedule**: human-readable, simple for a non-technical person. A few AWS CLI commands are OK.
3. **Instance size** easily configurable.
4. **Manual start/stop** controls.
5. **Player allow list**: only listed players can join.
6. **IP allow list** (nice to have) to reduce load and DDoS. Needs research. Idea: learn IPs on first connect.
7. **Auto-update**: check for a new Minecraft version before each scheduled open.
8. **Backups to S3** every 15 min, keep the last 4 and delete older ones. Back up before any update.
9. **CloudFormation via TypeScript CDK**. Backup/recovery app code in **Java**.
10. Unit tests required. No CI/CD; deployments are manual.
11. Claude capabilities to help the operator (written later).
12. Code reviewed in VS Code.

## Findings so far
- Repo is empty apart from the README and empty `src/CDK`, `claude/notes`, and `claude/capabilities` folders.
- Toolchain: Node v26, CDK CLI 2.1149.0, Homebrew OpenJDK 27 at `/opt/homebrew/opt/openjdk`. That JDK is **not linked**: `java -version` fails on the system stub. Maven, Gradle and Docker are **not installed**.
- Example repo (mw2000/mcserver-cdk) uses ECS on EC2 (c5.large), `itzg/minecraft-server:latest`, and a public API Gateway toggle Lambda. Gaps:
  - No persistence: the world is lost on stop.
  - The EC2 instance bills even when the server is "off".
  - The API is unauthenticated.
  - Port 25565 is open to the world.
  - It uses Node 14 and has no logging.
  - Takeaway: use it as a reference for the shape of the solution, not as a base.
- Minecraft credentials: most likely **not needed**. The server checks players against Mojang/Microsoft in online mode, and the allow list uses usernames/UUIDs. To confirm in research.

---

## Phase 0: Environment setup
- [x] 0.1 Install JDK 25 LTS (`brew install openjdk@25`) and set `JAVA_HOME`/`PATH` in `~/.zshrc`.
- [x] 0.2 Choose the Java build tool (Gradle wrapper recommended, so nothing global needs installing). Target Java 25.
- [x] 0.3 Docker: installed Colima + docker CLI + buildx (2026-11-21).
- [ ] 0.4 Verify AWS access via the AWS MCP: account ID, region, `cdk bootstrap` status.
- [x] 0.5 Scaffold `.gitignore` (node_modules, cdk.out, build/, .DS_Store).

## Phase 1: Deep research ✅ done 2026-11-21. See `research.md`
- [x] 1.1 **Server image**: evaluate `itzg/minecraft-server` (env vars for VERSION=LATEST, TYPE, MEMORY, ENABLE_WHITELIST/WHITELIST/ENFORCE_WHITELIST, OPS, RCON, ONLINE_MODE). Java vs Bedrock edition (ask the user). Vanilla vs Paper.
- [x] 1.2 **Compute**: Fargate vs ECS-on-EC2.
  - Cost per hour.
  - Start-up time.
  - Scale to zero (both the service and the instance when off).
  - Spot.
  - How the instance size maps to Fargate CPU/memory.
- [x] 1.3 **Storage/persistence**: EFS live volume plus S3 snapshots, or S3-only restore on boot (cheaper, slower start). World consistency: RCON `save-off` / `save-all flush` / `save-on` around snapshots.
- [x] 1.4 **Networking/addressing**:
  - Fargate gets a new public IP each start. Options: Route 53 record updated on start (needs a domain), Elastic IP (EC2 only), or NLB (~$16+/mo).
  - Decide how players find the server.
- [x] 1.5 **IP allow list feasibility**:
  - Security-group ingress per IP.
  - Rules limits (60 per SG by default).
  - Dynamic residential IPs.
  - "Learn on first connect" flow: a log/connection-attempt watcher, or a self-service "register my IP" link.
  - AWS Shield Standard / NACL options.
  - Whether it's worth it vs whitelist + online mode.
- [x] 1.6 **Schedule format**: a human-friendly config, e.g. YAML `Fri 6pm-11pm`, `timezone: America/Chicago`. Translate it to EventBridge Scheduler cron with timezone support. Decide where the config lives (CDK context file vs SSM Parameter, so it can change without a redeploy).
- [x] 1.7 **Manual controls**: CLI scripts (`aws ecs update-service --desired-count`) vs Lambda + Function URL with IAM auth vs SSM document. Ideally simple for a non-technical person.
- [x] 1.8 **Update flow**:
  - How to detect a new version (Mojang version manifest).
  - With `VERSION=LATEST`, does restarting = updating?
  - Pre-update backup ordering.
  - Rollback if the new version breaks the world.
- [x] 1.9 **Backup service design (Java)**:
  - Sidecar container in the task vs scheduled Lambda vs ECS scheduled task.
  - RCON client library.
  - Zip/tar format.
  - S3 key scheme.
  - Retention via code (keep 4) vs S3 lifecycle. Lifecycle can't count, so retention goes in code.
  - Final backup on shutdown (SIGTERM, ECS stopTimeout up to 120s).
- [x] 1.10 **Idle auto-shutdown** (optional): stop when 0 players for N minutes, to save cost.
- [x] 1.11 **Security**:
  - Least-privilege IAM.
  - RCON password in Secrets Manager and never exposed publicly.
  - Who can start/stop.
- [x] 1.12 **Cost estimate** for a typical schedule (e.g. 20 hrs/week).
- [~] 1.13 Write findings and decisions to `claude/notes/research.md` and `claude/notes/decisions.md` (ADR style), then review them with the user.

## Phase 2: Design ✅ approved 2026-11-21 (`design.md`)
- [x] 2.1 Architecture diagram plus a component list.
- [x] 2.2 Construct API (props): `schedule`, `size`, `allowedPlayers`, `allowedIps`, `ops`, `minecraftVersion`, `backup: { intervalMinutes, retain }`, `domain?`.
- [x] 2.3 Stack split: e.g. persistent `DataStack` (S3, EFS, retain policies) vs `ServerStack` (ECS, schedules), so world data survives stack deletion.
- [x] 2.4 Operator config file format (single file the non-technical person edits) plus validation rules.
- [x] 2.5 Review the design with the user before building.

## Phase 3: CDK development (`src/CDK`)
- [x] 3.1 `cdk init` TypeScript app; ESLint/Prettier; Jest.
- [~] 3.2 Construct `MinecraftServer` (L3) in `lib/`, with the app in `bin/`.
- [x] 3.3 VPC (public subnets only, no NAT, to save cost).
- [x] 3.4 S3 backup bucket (encrypted, versioning decision, block public access, RETAIN).
- [x] ~~3.5~~ n/a (no EFS; host disk + S3) Persistent volume (EFS, if chosen) with access point and RETAIN.
- [x] 3.6 ECS cluster, task definition (server container + backup sidecar), service at desiredCount 0 by default, logs to CloudWatch.
- [x] 3.7 Configurable size → CPU/memory plus the JVM `MEMORY` env var.
- [x] 3.8 Security group: 25565 open to the world, or to allow-listed IPs; RCON never public.
- [ ] 3.9 Player allow list → server env/config; update without a redeploy if feasible.
- [x] 3.10 Schedule: parse the human-readable config into EventBridge Scheduler start/stop schedules (timezone aware).
- [x] 3.11 Start/stop control mechanism (per 1.7).
- [x] 3.12 DNS/IP publishing (per 1.4).
- [ ] 3.13 IP allow-list mechanism (per 1.5), if adopted.
- [~] 3.14 Pre-open update check plus pre-update backup hook.
- [~] 3.15 IAM least privilege for every role; RCON secret in Secrets Manager.
- [~] 3.16 Stack outputs: server address, bucket name, control commands.
- [~] 3.21 **Multiple worlds** (decision 18): `active-world` + `snapshot-request` SSM params ✅; tag-based retention ✅; `mc world list/new/load/save/delete` in bash + PowerShell (with 3.11 scripts).
- [x] 3.17 Cost guardrails: AWS Budget alert (~$15/mo, email TBD) and a long-running-task alarm. **No idle auto-shutdown** (decision 7).
- [x] 3.18 CloudWatch dashboard **Service Health**:
  - server running/desired count, task/instance status
  - container CPU/memory, JVM/TPS if available
  - online player count (custom metric from the backup sidecar via RCON `list`)
  - last-backup age and backup success/failure
  - restore/update job results, schedule invocations/failures, error log widget
  - alarms: backup stale > 30 min while running, task crash loop, schedule failure
- [x] 3.19 CloudWatch dashboard **Costs**:
  - `AWS/Billing EstimatedCharges` total and per service (requires enabling billing alerts)
  - server-hours this month (custom metric), S3 bucket size/object count
  - Cost Explorer custom widget (cached, month-to-date by service), budget status
- [ ] 3.20 Cost-allocation tag (`project=minecraft-server`) on all resources.

## Phase 4: Java application (backup / restore / update)
- [x] 4.1 Gradle project skeleton, Java LTS, AWS SDK v2, JUnit 5, Mockito.
- [x] 4.2 RCON client (`save-off`, `save-all flush`, `save-on`, `list` players).
- [x] 4.3 Snapshot: archive the world dir → upload to S3 with a timestamped key.
- [x] 4.4 Retention: keep the newest 4 and delete older ones; never delete the only/last-good snapshot.
- [x] 4.5 Scheduler loop every 15 min (configurable); graceful final backup on SIGTERM.
- [x] 4.6 Restore: on startup, if the world is missing/empty, pull the latest snapshot. Also a manual "restore snapshot X" command.
- [x] 4.7 Update check: compare the current version vs the Mojang manifest and trigger a backup before updating.
- [x] 4.8 Container image (Dockerfile) for the Java app, built by CDK assets.
- [x] 4.10 **Worlds (Java)**:
  - `WorldId` ✅ (`<name>-<createdVersion>`); `SnapshotKey` with world segment ✅
  - `WORLD.json` read/write (created/last version, lastPlayedAt, holdVersion)
  - restore of the active world; a fresh world when it has no snapshots
  - per-world downgrade guard
  - `snapshot-request` polling, manual snapshot with label
  - the updater only touches the active world and honors its hold
- [x] 4.11 **Restore renders whitelist.json / ops.json** from the SSM comma lists (`Alice,Bob` or `-`). It resolves names to UUIDs via the Mojang API, cached in `worlds/<server>/_meta/uuids.json`.
- [x] 4.12 **Sidecar config sync loop (every ~1 min while running):**
  - apply whitelist/ops diffs via RCON (`whitelist add/remove`, `op/deop`)
  - handle `snapshot-request` (`<ts>|<label>`): take a manual/ snapshot tagged `label=<label>`, then reset to `none`
  - write WORLD.json (`createdVersion`, `lastVersion`, `lastPlayedAt`, `holdVersion`), pretty-printed and flat, because the bash script greps it
  - write LATEST.json `{ "key": ... }`
- [~] 4.9 Structured logging, plus metrics if useful (last-backup-age alarm).

## Phase 5: Testing
- [ ] 5.1 CDK unit tests (Jest + `aws-cdk-lib/assertions`) for:
  - resources/props
  - IAM policies
  - SG rules
  - schedules
  - retain policies
  - snapshot test
- [ ] 5.2 Schedule-parser unit tests (edge cases: overnight ranges, timezones, invalid input).
- [x] 5.3 Java unit tests: RCON (mocked socket), retention logic, S3 key parsing, archive round-trip, restore selection, update check.
- [x] 5.4 Java integration tests (optional): S3 via LocalStack/Testcontainers if Docker is available.
- [~] 5.5 `cdk synth` and cdk-nag security checks.
- [ ] 5.6 Manual deploy to the AWS account → end-to-end checklist:
  - Connect with the Minecraft client.
  - Non-allow-listed player rejected.
  - Backup appears every 15 min; only 4 kept.
  - Stop/start keeps the world.
  - Schedule fires.
  - Update path works.
  - Restore from snapshot works.
- [ ] 5.7 Cost check after a few days of running.

## Phase 6: Documentation
- [x] 6.1 README: what it is, architecture, prerequisites, deploy steps.
- [x] 6.2 Operator guide (non-technical): edit the schedule, add/remove players, start/stop, change size, restore a backup, with copy-paste commands.
- [x] 6.3 Developer guide: project layout, build/test commands, construct props reference.
- [x] 6.4 Troubleshooting and cost notes.
- [x] 6.5 Keep `claude/notes/decisions.md` current.

## Phase 7: Claude capabilities (`claude/capabilities`)
- [x] 7.1 Skill: start/stop server and check status.
- [x] 7.2 Skill: change schedule (natural language → config → apply).
- [x] 7.3 Skill: manage the player allow list and IP allow list.
- [x] 7.4 Skill: list/restore backups.
- [x] 7.5 Skill: change server size and deploy.
- [ ] 7.6 Test each skill end-to-end against the deployed stack.

---

## Answers from the user (2026-11-21)
1. **Java Edition, vanilla.**
2. **~4 hrs/week, 6–8 players.** This is small, so a few vCPU and ~4–8 GB RAM should be enough (to confirm in research).
3. **No domain.** The user wants a **persistent AWS IP** (Elastic IP).
   - Research note: Fargate tasks **cannot** attach an Elastic IP directly. Options:
     - (a) ECS on EC2 with an EIP on the instance. Cheapest; an idle EIP costs ~$3.60/mo.
     - (b) Fargate behind an NLB with EIPs. ~$16+/mo base.
     - (c) Fargate plus a Lambda that re-points something on start.
   - Leaning toward (a); decide in 1.2/1.4.
4. **Region: us-east-1.** Timezone still to confirm.
5. **No budget target, but "only use what we need"**: minimize always-on cost.
6. **No existing world.** Start fresh.

## Environment decisions
- **Java 25 LTS** (Homebrew `openjdk@25`). `JAVA_HOME` is set in `~/.zshrc`, with a backup at `~/.zshrc.bak-20261121`. JDK 27 stays installed but unused.

7. **Timezone: US Eastern** (`America/New_York`, DST-aware).

## Open questions for the user
- (none currently)

## Scaffold notes (2026-11-21)
- **CDK** (`src/CDK`): aws-cdk-lib 2.278, TS 7 (`tsc` no-emit) + `tsx` runner, Jest 30 + `@swc/jest`, zod 4, yaml, cdk-nag 3 (`Validations.of(app).addPlugins`). 33 tests passing.
  - `npm audit`: moderate glob/minimatch advisories in Jest's dev-only deps; ignore unless a non-breaking fix appears.
- **Java** (`src/app`): Gradle 9.9.2 wrapper, Kotlin DSL, `buildSrc` convention plugin `mc.java-conventions`, version catalog. Modules `common`, `sidecar`, `lambdas`. JUnit 6.1.3, AssertJ, Mockito, `-Werror`. 23 tests passing. Integration tests are tagged `integration` and run with `./gradlew integrationTest`.
  - Fat jars: `sidecar-all.jar` (~35 MB), `lambdas-all.jar` (~61 MB). **TODO:** trim them by excluding unused SDK HTTP clients (netty/apache) and only shipping what each Lambda needs. Consider splitting the Lambdas into separate modules.
  - Sidecar image (`sidecar/Dockerfile`, Corretto 25 AL2023, UID 1000) builds for arm64 and runs under Colima.
- **Shells don't load ~/.zshrc** in Claude's Bash tool. Prefix Gradle with `export JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home`.
- VS Code: `.vscode/settings.json` points the Java extension at JDK 25; extension recommendations are listed.

## Phase 3 progress notes
- **2026-11-21: network, storage and runtime config done.** 53 CDK tests; cdk-nag is clean with explicit acknowledgements: VPC7 flow logs, EC23 open game port, S1 access logs, SMG4 rotation, and L1/IAM4 on the CDK-managed custom-resource provider.
  - `Network`:
    - VPC 10.42.0.0/16, 2 public subnets, no NAT
    - S3 gateway endpoint
    - security group with 25565 only, optional prefix-list allow list
    - retained Elastic IP
  - `Storage`:
    - S3 with SSE-S3, TLS-only, versioning (7-day noncurrent), RETAIN
    - lifecycle: shutdown/ and pre-update/ 60 days, abort multipart after 1 day
  - `RuntimeConfig`:
    - six SSM params **seeded once** via AwsCustomResource (`Overwrite:false`, ignore ParameterAlreadyExists, no update/delete)
    - RCON secret (RETAIN)
  - Outputs: `ServerAddress` (EIP:25565) and `BackupBucketName`.
- **Design refinement.** The SSM `whitelist` param is a JSON array `[{name, uuid?}]` and `ops` is a JSON array of names. Both are always non-empty strings (SSM rejects ""). The `restore` init container will render `whitelist.json`/`ops.json` into /data, or the task will map them to the itzg env; decide in 3.6/3.9. An empty player list = nobody can join (safe default).
- Consumers of seeded params must `node.addDependency(param.seed)`. Putting that dependency inside the construct caused a cycle.
- **2026-11-21: images, compute and the ECS service done** (76 CDK tests, cdk-nag clean; Java 49 tests).
  - `Images`: the itzg mirror (`assets/minecraft-image`, build arg `ITZG_TAG`, rejects `latest`) and the sidecar, both DockerImageAssets for linux/arm64. The sidecar Dockerfile is multi-stage and compiles with the Gradle wrapper inside Docker.
  - `Compute`:
    - **explicit LaunchTemplate**; the default App falls back to a launch *configuration* without the cdk.json flag, which tests caught
    - m8g ARM AL2023 ECS AMI, IMDSv2, 30 GB gp3 encrypted
    - ASG 0..1, capacity provider with managed scaling 100% + termination protection
    - user data: chown /var/lib/minecraft, ECS_CONTAINER_STOP_TIMEOUT=300s, EIP associate with retries, then poweroff on failure (no `exit`, since CDK appends ECS_CLUSTER)
  - `ServerService`:
    - host network, restore → minecraft (HEALTHY) → backup
    - stop timeouts 120/300
    - VERSION from SSM, RCON from Secrets Manager
    - whitelist/ops via files (no WHITELIST env)
    - service desiredCount 0, min 0 / max 100, ECS Exec, circuit breaker without rollback
    - task role scoped to `worlds/<server>/*` and `/minecraft/<server>/*`
  - `cdk.context.json`: AZ lookup for the real account (us-east-1a/b). m8g.{medium,large,xlarge} are offered in 1a, 1b, 1c, 1d, 1f (checked 2026-11-21).
- **Open items to verify at first deploy:**
  - whether the AL2023 ECS AMI ships the AWS CLI (the script falls back to `dnf install awscli-2`)
  - that ecs.service starts only after user data finishes
  - per-container stop timeouts under reverse ordering
  - whether CFN re-applies DesiredCount=0 on service updates (`mc deploy` will refuse while running anyway)
  - host-mode task IAM role credentials (`ECS_ENABLE_TASK_IAM_ROLE_NETWORK_HOST`)
- **2026-11-21: scheduling and updater infra done** (90 CDK tests; 92 Java tests; cdk-nag clean).
  - Java `lambdas`:
    - `ScheduleParser`: friendly errors; DST-hour, overlap, midnight and week-wrap checks; one-off vs weekly overlap
    - `SessionPlanner`: rolling **21-day horizon of concrete at() schedules**
    - `ScheduleReconciler`: set diff on deterministic names like `start-20261127T1850`
    - `ScheduleReconcilerHandler`: `{"validate": yaml}` mode returns errors plus the next sessions in human form
    - The Lambda jar dropped from 61 to 27 MB by excluding Apache/Netty clients.
  - CDK:
    - `Alerts`: SNS topic with optional email
    - `Updater`: Fargate ARM 0.25 vCPU / 512 MB task, sidecar `update` mode, may write only `version`
    - `Scheduling`: group `minecraft-<server>`, scheduler role (UpdateService on the service, RunTask on the updater family, PassRole), reconciler Lambda (java25 arm64, concurrency 1)
    - Scheduling triggers: SSM change rule, nightly 03:30 ET schedule, deploy-time Trigger
    - `javaLambdaCode()` bundles locally with Gradle when JDK 25 is found, otherwise in Docker. Tests skip bundling via `aws:cdk:bundling-stacks: []`.
  - New outputs for scripts: `ScheduleFunctionName`, `UpdaterTaskDefinitionArn`, `UpdaterSecurityGroupId`, `PublicSubnetIds`, `AlertTopicArn`.
- **Open item:** verify the universal-target input casing (`Cluster`/`Service`/`DesiredCount`) on first deploy, e.g. with a one-off schedule 3 minutes out.
- **2026-11-21: operator scripts done.**
  - `scripts/mc` (bash 3.2-compatible, needs only the AWS CLI, curl, sed and awk), `scripts/mc.ps1` (PowerShell 5.1+), and the `scripts/mc.cmd` wrapper.
  - Commands: setup, status, address, start [--update], stop, schedule show/edit/check, players add/remove/op/deop, world list/new/load/save/delete, backups, restore, version [hold], logs, deploy.
  - 32 behaviour tests run the real scripts against a fake AWS CLI (`test/scripts/fakes/fake-aws.mjs`); they cover both shells when `pwsh` is present. **pwsh is not installed yet**, so the PowerShell tests are skipped (`brew install --cask powershell`).
  - Design changes:
    - player lists are comma-separated, not JSON
    - stack outputs have fixed logical ids
    - validate mode returns a base64 `report` so bash needs no JSON parser
- **2026-11-21: Java application done.** 161 unit tests plus 7 real-server integration tests (Testcontainers + Colima against `itzg/minecraft-server:2026.11.0-java25` running vanilla 26.3).
  - **common:**
    - `ObjectStore`/`S3ObjectStore` (sync S3; snapshots are written to a temp file, then a single PUT)
    - `Parameters`/`SsmParameters`, `Notifier` (SNS, never throws), `ServiceControl` (turn own service off)
    - `RconClient`, `WorldArchiver` (tar.gz + SHA-256; traversal/symlink-safe extract)
    - `SnapshotStore`: upload, verify, LATEST/WORLD.json, prune-keep-N with a shrink guard and LATEST protection, copy, checksum-verified download
    - `HttpMojangApi`: manifest with SHA-1 check, Java requirement, profile lookup
    - Test fixtures: in-memory S3/SSM, fake RCON, fake Mojang, recording notifier
  - **sidecar:**
    - `RestoreCommand`:
      - downgrade guard (snapshot version and WORLD.json)
      - fallback over corrupt snapshots
      - restore-key handling plus reset
      - world-id marker for instance reuse
      - whitelist/ops rendering with a UUID cache in `_meta/uuids.json`
      - turns the service off and emails on refusal
    - `BackupService`:
      - 15-min auto snapshots, skipped when nobody has played
      - manual snapshot requests
      - live player sync
      - EMF metrics: PlayersOnline, TickTimeMs, LastBackupAgeSeconds, ServerUp, BackupSuccess/Failure/Bytes
      - shutdown: kick, save-off, flush, snapshot; falls back to archiving files when RCON is already gone
      - alerts after 2 consecutive failures
    - `UpdateCommand`: pinned, held, up to date, Java too new, notify, auto (pre-update copy, then version bump, then email), fail-safe
  - **RCON finding (verified against the real 26.3 server):** sending a command and a type-200 sentinel back-to-back makes the server **close the connection**. Sequentially, the sentinel still answers `Unknown request c8`. RconClient sends one packet at a time; a payload under 4096 bytes ends a reply, and a full 4096-byte payload waits 300 ms for continuations. 26.3 reply strings confirmed: `There are N of a max of M players online`, `Saved the game`, `Average time per tick: Xms`, `Removed X from the whitelist`, `Reloaded the whitelist`.
  - CDK: fixed cluster/service names `minecraft-<server>`; restore/backup env CLUSTER_NAME, SERVICE_NAME, ALERT_TOPIC_ARN; task role `ecs:UpdateService` on its own service plus `sns:Publish`.
  - Gradle: `./gradlew integrationTest` auto-points Testcontainers at the Colima socket.
- **2026-11-21: dashboards and alarms done (not deployed).** 159 CDK/script tests; synth clean.
  - `Monitoring` construct, both dashboards:
    - `Minecraft-<server>-Health`:
      - header with address and commands
      - machine running / players single values and the alarm status panel
      - graphs: players, tick time (50 ms line), minutes since last backup (30-min line), backup OK/failed, ECS CPU/memory, schedules fired/errors, server machine
      - log tables: updates/restores, recent errors/warnings
    - `Minecraft-<server>-Costs`:
      - single values: account month-to-date, server hours in range, backup MB/files
      - graphs: per-service SEARCH of AWS/Billing (us-east-1) and total with a budget line, server hours/day, backup MB
      - setup hint for billing alerts
  - 6 alarms → alert topic (missing data = not breaching, since a stopped server is normal):
    - backup-stale (>30 min, 2×5 min)
    - backup-failures (≥2 in 30 min)
    - lag (tick >50 ms, 3×5 min)
    - running-long (8 h, reminder only)
    - schedule-errors (Scheduler TargetError + Dropped)
    - schedule-sync-errors (reconciler Lambda Errors)
  - EventBridge crash email: ECS task STOPPED with EssentialContainerExited/TaskFailedToStart for `service:minecraft-<server>`.
  - AWS Budget `minecraft-<server>-monthly` ($15): email at 80% actual and 100% forecast, to the alert topic (with a Budgets publish policy) plus the alerts email.
  - ASG GroupInServiceInstances metrics enabled (free). Outputs `HealthDashboardUrl`, `CostsDashboardUrl`.
  - Deviations from decision 12:
    - **No Cost Explorer custom widget.** Billing metrics plus the budget forecast cover it without another Lambda or the $0.01/call CE API.
    - **The budget is account-wide.** A tag-scoped budget needs the cost-allocation tag activated, which takes about 24 h and isn't automatable at first deploy. Revisit after the first month.
- **Still to do before the first deploy:**
  - SSM console runbooks Minecraft-Start/Stop (design 1, "console button")
  - an operator IAM policy
  - docs (Phase 6)
  - Claude capabilities (Phase 7)
- **2026-11-21: pre-deploy work done.**
  - `Control` construct:
    - SSM Automation runbooks `Minecraft-<server>-Start`/`-Stop` (caller's permissions, wait for runningCount)
    - managed policy `minecraft-<server>-operator`, scoped to this server; a test derives the CLI calls from `scripts/mc` and checks each against the policy
    - outputs `OperatorPolicyArn` and `ConsoleStartStop`
  - New command `mc schedule set <file>` (non-interactive, for Claude).
  - Fixed: bash wait loops never advanced when MC_POLL_SECONDS=0. The fake AWS now emulates the sidecar resetting `snapshot-request`.
  - Docs: README, docs/FIRST_DEPLOY.md (tools, settings, deploy, one-time account settings, verification checklist, updates, teardown), docs/OPERATOR_GUIDE.md (non-technical), docs/DEVELOPER_GUIDE.md.
  - Claude skills in `claude/capabilities/`: minecraft-server-control, -schedule, -players, -worlds, -server-admin. Symlinked into `.claude/skills/`.
  - **Not done until there is a real deploy:** TASKS 5.6 (end-to-end checklist in FIRST_DEPLOY.md), 5.7 (cost check), 7.6 (test the skills against the deployed stack). PowerShell tests still need `pwsh`.
- **2026-11-23: world select/mode/seed, connections, IP filtering, quick reference.**
  - Real 26.3 log lines: refused = `NAME (/IP:PORT) lost connection: You are not white-listed on this server!`; not signed in = `... lost connection: Disconnected`. The success line (`NAME[/IP:PORT] logged in with entity id`) was NOT exercised against the real server; check at first deploy.
  - Fixed: `world load --upgrade` skipped the pre-update backup; pre-update saves could not be restored; `mc restore` of an older version.
  - `mc.ps1` mirrors all of this but has still never been run (no pwsh).
- **2026-11-23:** schedule emptied; `docs/GETTING_STARTED.md` added; live test plan and suspected problems in `claude/notes/TESTING.md` (replaces the 5.6 checklist).
