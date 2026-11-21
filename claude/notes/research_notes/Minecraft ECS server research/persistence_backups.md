# World Persistence and S3 Backup Architecture (Minecraft Java on ECS, Java 25 backup code)

Research date: 2026-11-21. Region: us-east-1. Context: new vanilla world, 6-8 players, about 4 h/week.
Prices come from the AWS Price List API (GetProducts, us-east-1), queried 2026-11-21. Some sources are marked "(not re-fetched this session)". Those are canonical AWS doc URLs cited from background knowledge, and the report writer should treat them as lower-confidence.

## 1. Live world storage options on ECS (EFS vs ECS-managed EBS vs ephemeral + S3 restore)

### Takeaway
At this scale (a world under a few GB, about 17 h/month of play), storage cost hardly matters. The deciding factors are I/O latency and how simple each option is to run. The recommended design is ephemeral task storage (or an ECS-managed EBS volume with delete-on-termination), with S3 as the system of record: restore on boot, upload on a schedule, upload on stop. EFS is the main alternative. It is the simplest way to get "persists by itself" storage on Fargate, and it is what minecraft-ondemand uses. Its costs are NFS latency (~1 ms reads, ~2.7 ms writes per operation) and a high per-GB price ($0.30/GB-mo Standard). ECS-managed EBS volumes do not persist across service tasks. They are always new volumes, either empty or created from an EBS snapshot, so they work as fast scratch disks, not durable storage.

### Cited Findings
**EFS**
- EFS Regional, General Purpose mode: latency is ~1 ms for reads and ~2.7 ms for writes. One Zone is ~1 ms read and ~1.6 ms write. These are "best-case performance under optimal conditions." — [EFS performance](https://docs.aws.amazon.com/efs/latest/ug/performance.html)
- AWS says Max I/O "has higher per-operation latencies… we recommend always using General Purpose performance mode". Max I/O is described as a previous-generation mode and is not supported with Elastic throughput or One Zone. — [EFS performance](https://docs.aws.amazon.com/efs/latest/ug/performance.html)
- AWS recommends Elastic throughput for spiky workloads (average-to-peak ratio ≤5%). It bills per GB read and written. Bursting mode's baseline is 50 KiBps per GiB, with a 1 MiBps metered floor. Bursting can reach at least 100 MiBps while credits last. — [EFS performance](https://docs.aws.amazon.com/efs/latest/ug/performance.html)
- "Every NFS request is accounted for as 4 KB of throughput, or its actual request and response size, whichever is larger". This matters for many small region-file writes. — [EFS performance](https://docs.aws.amazon.com/efs/latest/ug/performance.html)
- EFS storage is $0.30/GB-mo for Standard, $0.16/GB-mo for One Zone, $0.016/GB-mo for IA with Elastic Throughput, and $0.008/GB-mo for Archive. Elastic Throughput costs $0.03/GB read and $0.06/GB written. Provisioned throughput is $6.00 per MiBps-month. — AWS Price List API (AmazonEFS, us-east-1); [EFS pricing page](https://aws.amazon.com/efs/pricing/)
- EFS pricing page: "There is no minimum fee or setup charge"; cross-AZ mount-target access costs $0.01/GB each way. — [EFS pricing](https://aws.amazon.com/efs/pricing/)
- minecraft-ondemand stores world and server properties on EFS: "EFS is where the world data and server properties are stored, and persists between runs." It mounts EFS through an Access Point (UID/GID 1000) at `/data` with in-transit encryption. — [doctorray117/minecraft-ondemand](https://github.com/doctorray117/minecraft-ondemand)

**ECS-managed EBS**
- ECS can attach "one EBS volume per task", and "it must be a new volume. You can't attach an existing Amazon EBS volume to a task. However, you can configure a new Amazon EBS volume at deployment using the snapshot of an existing volume." — [Use Amazon EBS volumes with ECS](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/ebs-volumes.html)
- "Volumes that are attached to tasks that are managed by a service aren't preserved and are always deleted upon task termination." — [ECS EBS volumes](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/ebs-volumes.html)
- Standalone tasks can set `deleteOnTermination` (default `true`). With `false`, "Amazon ECS leaves the volume in your account". The next task still cannot reattach that volume. It can only start from a snapshot of it. — [TaskManagedEBSVolumeTerminationPolicy](https://docs.aws.amazon.com/AmazonECS/latest/APIReference/API_TaskManagedEBSVolumeTerminationPolicy.html); [ECS EBS volumes](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/ebs-volumes.html)
- Supported on Fargate platform version 1.4.0+ (Linux), on EC2 Nitro instances with ECS-optimized AMI 20231219+, and on ECS Managed Instances. Not supported for Fargate tasks in the `use1-az3` AZ. The task definition must set `configuredAtLaunch: true`, and an ECS infrastructure IAM role (`AmazonECSInfrastructureRolePolicyForVolumes`) is required. — [ECS EBS volumes](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/ebs-volumes.html); [Defer volume configuration](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/specify-ebs-config.html)
- When a volume is created from a snapshot, you can set `volumeInitializationRate` (MiB/s) so the volume is fully initialized in a predictable time. Without it, snapshot-restored blocks lazy-load. — [ECS EBS volumes](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/ebs-volumes.html)
- gp3 costs $0.08/GB-month. EBS snapshots cost $0.05/GB-month. — AWS Price List API (AmazonEC2, us-east-1)

**Ephemeral task storage**
- Fargate `ephemeralStorage` (platform 1.4.0+) expands task storage beyond the default. It is lost when the task stops. — [ECS task definition parameters (Fargate)](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/task_definition_parameters.html)
- Fargate gives 20 GiB of ephemeral storage by default, expandable to 200 GiB. The extra storage is billed per GB-hour. — (not re-fetched this session) [Fargate task ephemeral storage](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/fargate-task-storage.html)

### Inferences
- Rough monthly cost for a 2 GB world: EFS Standard is about $0.60/mo, plus Elastic throughput I/O (cents). gp3 attached only while the task runs is about $0.08 × 2 GB × (17 h / 730 h) ≈ $0.004/mo, though the volume must be at least 1 GiB. S3 Standard backups hold 4 rolling snapshots plus the pre-update and shutdown copies, so ~6 × 1 GB compressed × $0.023 ≈ $0.14/mo. All options cost under $1/month, so performance and simplicity should decide.
- The Minecraft server writes chunks to region files (`.mca`, 4 KiB sector-aligned) through a background IO thread, and autosaves every ~5 min (6000 ticks). With EFS's ~2.7 ms per write op, autosaves and `save-all flush` take longer and can lengthen the brief "freeze" from `save-all flush`. With 6-8 players this is usually tolerable. Community reports of EFS lag (not verified here) mostly involve large modded servers.
- Ephemeral + S3 gives local-disk latency, the same backup and restore path every time (the restore path is exercised on every boot, so it stays tested), and no NFS or security-group setup. The downside is that hard task loss (OOM-kill, host failure, SIGKILL before the final upload) loses up to 15 minutes of play. EFS loses nothing in that case, because the live files survive.
- Recommendation: use ephemeral storage (or task-scoped EBS gp3 for guaranteed local block I/O on EC2/Fargate) with S3 as the source of truth. Choose EFS only if RPO≈0 on hard crashes matters more than simplicity and latency. Avoid EBS snapshots as the persistence mechanism (snapshot-per-stop plus `snapshotId` on the next launch). It works, but it needs extra orchestration (CreateSnapshot after stop, passing a new snapshotId on each RunTask or UpdateService), and restored volumes lazy-load unless you set an initialization rate.

### Gaps
- I found no authoritative benchmark of Minecraft chunk I/O on EFS vs EBS. Latency effects are inferred from the EFS per-op latency figures.
- I found no authoritative source for typical vanilla world sizes. The common rule of thumb is a few hundred MB for a modest world explored by 6-8 players, growing with exploration. Treat this as an estimate.
- S3→Fargate download throughput was not measured. As an estimate, a single-stream GET within a region usually runs at tens to low hundreds of MB/s, so a 1 GB tar.gz downloads and extracts in roughly 10-60 s. This should be benchmarked on the chosen task size, because Fargate network bandwidth scales with vCPU.

## 2. Consistency: safe snapshot sequence of a running server

### Takeaway
The sequence is `save-off` → `save-all flush` → archive the world directory → `save-on`, with `save-on` in a `finally` block. `save-off` does not stop every write (player, advancement, and stat files are still written). Copying without this sequence can capture region files the server is writing at that moment, which gives torn or corrupted chunks.

### Cited Findings
- `save-off`: "Disables the server writing to the level files (except player, advancement, stat files), in order to copy them for backup… All level changes are temporarily queued… This option is reset each time the server restarts." — [minecraft.wiki /save commands](https://minecraft.wiki/w/Commands/save)
- `save-all flush`: "All the players and chunks are saved to the data storage device immediately, freezing the server for a short time." Plain `save-all` only "Marks all chunks as needing to be saved. They get saved over time." — [minecraft.wiki](https://minecraft.wiki/w/Commands/save)
- itzg/docker-mc-backup sequence: wait for save-on → optional pre-save-all script → `save-off` + `save-all` → pre-backup script → create backup → pre-save-on script → `save-on` → post-backup script. `ENABLE_SAVE_ALL` and `ENABLE_SYNC` default to true. — [itzg/docker-mc-backup](https://github.com/itzg/docker-mc-backup)

### Inferences
- Use `save-all flush` rather than plain `save-all`. Without flush, chunk writes may still be in progress when the archive starts. After the flush command returns over RCON, the data is handed to the OS, so call `sync` or `fsync` on the directory if you want it on disk. That is what `ENABLE_SYNC` does in itzg.
- Because player, advancement, and stat files can still change during `save-off`, archive `playerdata/`, `advancements/`, and `stats/` with tolerance for files changing mid-read. Commons Compress writes the size in the tar header, so a file that grows during the read must be read fully first or copied to a byte buffer before writing the entry. These files are small.
- Always run `save-on` in `finally`, including on upload failure, and re-check after server restarts. `save-off` resets on restart, so there is no lasting risk, but a stuck `save-off` during a session means the world is not saved until `save-on`.
- Risks of copying without the sequence: a partially written `.mca` sector, a `level.dat` written mid-copy (the server writes `level.dat_old` as a fallback), and inconsistency between region files and entity or POI files. The result can be chunks lost or reset in the restored world.
- Optionally skip the 15-min backup when no players are online and nothing has changed (itzg's `PAUSE_IF_NO_PLAYERS`). The server shuts down when idle anyway.

### Gaps
- minecraft.wiki does not document a full backup procedure (confirmed on the page). The "archive while saves are off" step comes from the itzg implementation and community practice.

## 3. Where should the backup code run? (sidecar vs Lambda vs ECS scheduled task)

### Takeaway
Use a sidecar container in the same task, written in Java 25, sharing the world volume and talking RCON over `localhost`. It is the only option that can reach the files on ephemeral or EBS storage, the only one that can take a final backup inside the task's SIGTERM window, and it costs nothing extra. Lambda and ECS scheduled tasks can reach the files only when the world lives on EFS. They add VPC, NFS, RCON-network, and secret plumbing, and they still need a separate mechanism for the shutdown backup.

### Cited Findings
- itzg/docker-mc-backup is designed as a sidecar. It mounts the server's `/data` read-only, uses `RCON_HOST=localhost` and port 25575 by default, and supports `BACKUP_INTERVAL` (default 24h), `INITIAL_DELAY` (2m), `BACKUP_ON_STARTUP` (true), `PAUSE_IF_NO_PLAYERS`, and `CRON_SCHEDULE`. — [itzg/docker-mc-backup](https://github.com/itzg/docker-mc-backup)
- minecraft-ondemand runs an essential watchdog sidecar that "handles shutdowns", with the Minecraft container marked non-essential. — [minecraft-ondemand](https://github.com/doctorray117/minecraft-ondemand)
- ECS dependencies can be defined for both startup and shutdown: "When a dependency is defined for container startup, for container shutdown it is reversed." — [ContainerDefinition API](https://docs.aws.amazon.com/AmazonECS/latest/APIReference/API_ContainerDefinition.html)
- Lambda can mount EFS only through an access point while connected to a VPC. It has no way to mount task ephemeral storage or task-attached EBS. — (not re-fetched this session) [Lambda file system (EFS) config](https://docs.aws.amazon.com/lambda/latest/dg/configuration-filesystem.html)

### Inferences
| Option | Reaches files? | Final backup on shutdown? | Complexity | Cost | Reliability |
|---|---|---|---|---|---|
| (a) Sidecar in task (Java loop, `ScheduledExecutorService` or virtual-thread sleep loop) | Yes (shared bind volume, EBS, or EFS) | Yes, via SIGTERM plus dependsOn ordering | Lowest: one image, task role, RCON on localhost | ~0 (shares task CPU/mem, e.g. 256 CPU/512 MiB carved from task) | Fails only with the task, and the task is the only thing that needs backing up. A JVM crash in the sidecar can be made non-fatal (`essential: false`) or restarted with a `restartPolicy` |
| (b) Lambda on EventBridge schedule | Only with EFS (VPC Lambda + access point) | No. Lambda can't see task SIGTERM; it would need an EventBridge task-state rule that fires after the stop, too late for ephemeral storage | Medium-high: VPC config, EFS AP, RCON reachable over the network (open 25575 in SG, password in Secrets Manager), tar of up to GBs within the 15-min Lambda limit and its /tmp limits | Small but nonzero; runs every 15 min including when the server is off unless the schedule is toggled | Copying files over NFS from another host while the server writes needs RCON save-off coordination over the network. A Lambda timeout mid-backup can leave `save-off` set |
| (c) ECS scheduled task (EventBridge Scheduler → RunTask) | Only with EFS | No (same as Lambda) | Medium: separate task definition, VPC networking, RCON over network | Per-run Fargate minimum billing (1 min) × 96/day if left on | Cold start each time. Same cross-host coordination issues as (b) |
- Pre-update backups: if the update is done by changing the image tag or env (`VERSION`) and redeploying, the old task gets SIGTERM, and the sidecar's shutdown backup runs. Tag it `reason=pre-update` (for example by reading a marker or env var on the new task, or by always treating shutdown backups as pre-update candidates). A more explicit alternative: the deploy script calls the sidecar's tiny HTTP endpoint or runs `ecs execute-command` to "backup now, tag pre-update-<oldVersion>", waits for success, then deploys. itzg exposes the same idea as a `backup now` exec command. — pattern from [itzg/docker-mc-backup](https://github.com/itzg/docker-mc-backup)
- The new task can also take a pre-update backup at startup. If it detects that the `VERSION` it is about to run differs from the version recorded in the latest snapshot's metadata, it copies (S3 CopyObject) the latest snapshot to a `pre-update/` prefix before the server starts. This approach needs no RCON.

### Gaps
- Lambda /tmp and timeout specifics (15 min max, /tmp up to 10 GB) were not re-verified this session.

## 4. ECS task shutdown: SIGTERM, stopTimeout, dependsOn ordering, Spot

### Takeaway
**Fargate:** `stopTimeout` is at most **120 s** (default 30 s), with valid values 2-120. **EC2:** the API reference states **no 120 s cap**. If `stopTimeout` is unset, ECS uses the agent's `ECS_CONTAINER_STOP_TIMEOUT` (default 30 s). The ECS developer guide's Fargate page says "The maximum value is 120 seconds" without qualification, so the "120 s for EC2 too" assumption is not supported by the API reference. Shutdown order is the reverse of `dependsOn`. If the backup sidecar `dependsOn` the server container, the server stops first, and the sidecar stays up long enough to upload the final archive. Fargate Spot sends SIGTERM with a two-minute warning, so the full save + archive + upload must fit within 120 s.

### Cited Findings
- Fargate: "the max stop timeout value is 120 seconds and if the parameter is not specified, the default value of 30 seconds is used… The valid values for Fargate are 2-120 seconds." — [ContainerDefinition API](https://docs.aws.amazon.com/AmazonECS/latest/APIReference/API_ContainerDefinition.html)
- EC2: "if the `stopTimeout` parameter isn't specified, the value set for the Amazon ECS container agent configuration variable `ECS_CONTAINER_STOP_TIMEOUT` is used. If neither… are set, then the default values of 30 seconds for Linux containers…" No maximum is stated for EC2. Agent 1.26.0+ is required. — [ContainerDefinition API](https://docs.aws.amazon.com/AmazonECS/latest/APIReference/API_ContainerDefinition.html)
- Task-def page (Fargate variant): "If the parameter isn't specified, then the default value of 30 seconds is used. The maximum value is 120 seconds." — [Task definition parameters for Fargate](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/task_definition_parameters.html)
- `dependsOn`: "When a dependency is defined for container startup, for container shutdown it is reversed… If a container doesn't meet a dependency constraint or times out before meeting the constraint, Amazon ECS doesn't progress dependent containers to their next state." This requires Fargate PV 1.3.0+ or EC2 agent 1.26.0+. — [Task definition parameters](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/task_definition_parameters.html); [ContainerDefinition API](https://docs.aws.amazon.com/AmazonECS/latest/APIReference/API_ContainerDefinition.html)
- `startTimeout` bounds how long a container waits for its dependency (COMPLETE/SUCCESS/HEALTHY); for Fargate it is 2-120 s. — [ContainerDefinition API](https://docs.aws.amazon.com/AmazonECS/latest/APIReference/API_ContainerDefinition.html)
- `essential: true` means that if the container stops, all other containers in the task are stopped. — [ContainerDefinition API](https://docs.aws.amazon.com/AmazonECS/latest/APIReference/API_ContainerDefinition.html)
- Fargate Spot: "a two-minute warning is sent before a task is stopped. The warning is sent as a task state change event to Amazon EventBridge and as a SIGTERM signal to the running task." The event uses `stopCode: SpotInterruption`. "Failure to process this signal results in the task receiving a SIGKILL signal after the configured stopTimeout and may result in data loss or corruption." "A service with only one task is interrupted until capacity is available." — [Fargate capacity providers](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/fargate-capacity-providers.html)
- minecraft-ondemand runs on Fargate Spot (~$0.0149/h vs $0.049/h on-demand for its size) and relies on the watchdog to intercept termination and shut down safely. — [minecraft-ondemand](https://github.com/doctorray117/minecraft-ondemand)

### Inferences
- Recommended task layout:
  1. `restore` init container (optional, can be the same Java image in "restore" mode). It is non-essential and exits 0 after populating an empty volume. The server has `dependsOn: [{restore, SUCCESS}]`.
  2. `minecraft` (essential). `stopTimeout: 60-90`. The itzg/minecraft-server image traps SIGTERM and runs `stop`, which saves all chunks.
  3. `backup` sidecar with `dependsOn: [{minecraft, HEALTHY}]` (or START). Because of reversed shutdown ordering, ECS stops `minecraft` first and `backup` only after `minecraft` has exited. `stopTimeout: 120` (Fargate max). Mark the sidecar `essential: true` so the task dies if it dies, or `false` plus a `restartPolicy`, depending on preference.
- Order of events at shutdown: SIGTERM goes to `minecraft` → the server runs `stop` (a full save) and exits → ECS sends SIGTERM to `backup`. The sidecar's JVM shutdown hook (`Runtime.addShutdownHook`) or `jdk.internal.misc.Signal` / `sun.misc.Signal` handler then sees the server has stopped (no RCON needed, because files are quiescent), tars, uploads, prunes, and exits. If `minecraft` takes longer than its stopTimeout, it is SIGKILLed. The sidecar should then still upload, because it is only a fallback.
- Caveat to verify: on Fargate it is unclear whether the 120 s windows are per container sequentially or bounded overall by Spot's 2-minute reclaim. For Spot, assume a single ~120 s budget for server stop + archive + upload. A 1 GB world at ~50-100 MB/s fits. Much larger worlds might not. Practical mitigations: the sidecar can also listen for SIGTERM on itself in parallel, prefer zstd or fast gzip, and keep the 15-min snapshots as a fallback.
- The sidecar should treat a shutdown backup as optional if the server never started successfully (empty or unchanged world). Otherwise a failed restore could overwrite the newest good snapshot with an empty world. This ties into the restore guards in section 8.
- Docker sends the signal to PID 1. In the Java sidecar, run the JVM as PID 1 (exec form ENTRYPOINT) or use `--init`/tini so SIGTERM reaches the JVM.

### Gaps
- I found no AWS statement on whether reverse-dependency shutdown sequencing on Fargate gives each container its own full stopTimeout, or how it interacts with the Spot 2-minute reclaim. This should be tested.
- I did not fetch the AWS "Graceful shutdowns with ECS" blog, which the Fargate doc links.

## 5. S3 design: keys, retention, versioning, storage class, encryption, multipart

### Takeaway
Use sortable UTC timestamp keys under per-type prefixes, for example `worlds/<worldId>/auto/2026-11-21T19-45-00Z_<mcVersion>.tar.zst`, `.../pre-update/...`, `.../shutdown/...`. Enforce "keep last 4" in code: ListObjectsV2 on the `auto/` prefix, sort by key or LastModified, then DeleteObjects on everything after the 4th. Keep pre-update and shutdown copies under separate prefixes with an S3 Lifecycle age-based expiry (for example 30-90 days), because Lifecycle can't count. Use S3 Standard. IA and Glacier classes have minimum storage durations that make 15-minute churn more expensive. Use SSE-S3, the default and free. Versioning is optional. If enabled, add a lifecycle rule to expire noncurrent versions after a few days so deletes act as soft deletes without unbounded growth.

### Cited Findings
- S3 Standard costs $0.023/GB-month for the first 50 TB. Standard-IA is $0.0125, One Zone-IA $0.01, Glacier Instant Retrieval $0.004. — AWS Price List API (AmazonS3, us-east-1)
- Requests: PUT/COPY/POST/LIST cost $0.005 per 1,000. GET and others cost $0.004 per 10,000. Standard-IA PUTs are $0.01/1,000, and retrieval is $0.01/GB for SIA and $0.03/GB for GIR. — AWS Price List API (AmazonS3, us-east-1)
- SSE-KMS without a Bucket Key makes a KMS call per object request. "Using a bucket-level key for SSE-KMS can reduce AWS KMS request costs by up to 99 percent." — [S3 Bucket Keys](https://docs.aws.amazon.com/AmazonS3/latest/userguide/bucket-key.html)
- The minecraft-ondemand author recommends enabling bucket versioning "in case you need to reference old files or restore to a different version" and server-side encryption. — [minecraft-ondemand](https://github.com/doctorray117/minecraft-ondemand)
- itzg's tar method prunes by age (`PRUNE_BACKUPS_DAYS`, default 7) or by count (`PRUNE_BACKUPS_COUNT`, tar and rsync only). Restic uses `PRUNE_RESTIC_RETENTION` (default `--keep-within 7d`). — [itzg/docker-mc-backup](https://github.com/itzg/docker-mc-backup)
- Standard-IA and Glacier IR have a 30-day and 90-day minimum storage charge respectively, and a 128 KB minimum billable object size. — (not re-fetched this session) [S3 storage classes](https://aws.amazon.com/s3/storage-classes/)
- Since January 2023, all new objects are encrypted with SSE-S3 by default at no additional cost. — (not re-fetched this session) [S3 default encryption](https://docs.aws.amazon.com/AmazonS3/latest/userguide/default-encryption-faq.html)
- KMS customer-managed keys cost $1/month plus $0.03 per 10,000 requests. — (not re-fetched this session) [AWS KMS pricing](https://aws.amazon.com/kms/pricing/)
- DeleteObjects accepts up to 1,000 keys per request. ListObjectsV2 returns up to 1,000 keys per page (continuation token). Lifecycle rules filter by prefix, tags, size, and age, not by count. Rules include `NoncurrentVersionExpiration` with `NewerNoncurrentVersions` (keep N noncurrent versions) and `AbortIncompleteMultipartUpload`. — (not re-fetched this session) [DeleteObjects](https://docs.aws.amazon.com/AmazonS3/latest/API/API_DeleteObjects.html); [Lifecycle configuration elements](https://docs.aws.amazon.com/AmazonS3/latest/userguide/intro-lifecycle-rules.html)
- Single PUT max is 5 GB. Multipart parts are 5 MiB-5 GiB, with up to 10,000 parts. AWS recommends multipart for objects over 100 MB. — (not re-fetched this session) [Multipart upload overview](https://docs.aws.amazon.com/AmazonS3/latest/userguide/mpuoverview.html)

### Inferences
- Key format: `ISO-8601` UTC with `:` replaced by `-` (for example `2026-11-21T19-45-00Z`) sorts lexicographically by time, so the newest snapshot is the last key. Include the Minecraft version and a short reason (`auto|pre-update|shutdown|manual`) in the key or as object metadata or tags. For example, set `x-amz-meta-mc-version`, `x-amz-meta-sha256`, `x-amz-meta-uncompressed-bytes`, and `x-amz-meta-file-count` for restore validation.
- "Latest" pointer: write `worlds/<id>/LATEST.json` (key and sha256) only after a successful upload and verification. Restore reads the pointer. Without the pointer, a half-finished multipart upload can't appear as "latest" anyway, because S3 objects become visible only on CompleteMultipartUpload. The pointer still makes intent explicit and lets a manual restore pin a snapshot.
- Retention algorithm, run after each successful auto upload: list `auto/` → sort descending → keep the first 4 → DeleteObjects on the rest. Never prune before the new upload succeeds. With 4 × ~1 GB this costs ~$0.09/mo in storage. Request costs (~100 PUT/LIST per session) are negligible.
- Shutdown and pre-update copies: either code-based retention (keep last N) or a Lifecycle rule on those prefixes (expire after 30-90 days). Both are cheap.
- Versioning: with code-managed retention, versioning mostly protects against accidental deletes or overwrites (for example a bug pruning the wrong prefix). If enabled, add `NoncurrentVersionExpiration` (for example 7 days) and `AbortIncompleteMultipartUpload` (1 day). Deleted 15-min snapshots otherwise remain billable as noncurrent versions. For extra safety, Object Lock is overkill here.
- Storage class: S3 Standard. A 15-min snapshot deleted ~1 hour later in Standard-IA is still billed for 30 days, so IA costs more than Standard for rotating snapshots. Glacier IR's 90-day minimum is worse. Long-lived pre-update archives could transition to IA or GIR via Lifecycle after 30 days, but the savings are cents.
- Encryption: SSE-S3 (default, $0). SSE-KMS with a customer-managed key adds $1/mo for the key, and request costs that are trivial with Bucket Keys. It is worth it only for key-policy-level access control or CloudTrail auditing of decrypts.
- Multipart: the Transfer Manager and multipart-enabled async client handle this automatically (default part size 8 MiB). With 8 MiB parts, the 10,000-part limit caps objects at ~78 GiB, which is plenty.

### Gaps
- S3 storage-class minimum durations, KMS prices, and DeleteObjects/ListObjectsV2 limits were cited from canonical docs without re-fetching this session.

## 6. AWS SDK for Java v2 best practices

### Takeaway
Use the BOM `software.amazon.awssdk:bom` **2.59.7** (latest on Maven Central as of 2026-11-21) with `s3` and `s3-transfer-manager`. For streaming a tar archive of unknown length, use `S3AsyncClient` with multipart, either the CRT-based client (`aws-crt` 0.50.0) or the pure-Java `S3AsyncClient.builder().multipartEnabled(true)`, together with `AsyncRequestBody.fromInputStream(in, null, executor)` or `forBlockingInputStream(null)`. The pure-Java multipart client avoids a native dependency, which matters for slim, distroless, musl, or ARM images. Use `S3Client` (sync) for list, delete, and metadata calls. Credentials come automatically from the ECS task role through `DefaultCredentialsProvider` (container credentials endpoint). Set region explicitly to `Region.US_EAST_1` or via `AWS_REGION`, which ECS sets.

### Cited Findings
- The Transfer Manager uses multipart and byte-range fetches when built on the CRT-based S3 client "or the standard Java-based S3 async client with multipart enabled". Without `aws-crt` on the classpath, `S3TransferManager.create()` uses the Java-based client, with multipart enabled automatically. — [Transfer Manager guide](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/transfer-manager.html)
- Dependencies: BOM import plus `s3-transfer-manager`, with `software.amazon.awssdk.crt:aws-crt` only for the CRT variant. — [Transfer Manager guide](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/transfer-manager.html)
- Latest releases per Maven Central `maven-metadata.xml` (checked 2026-11-21): `software.amazon.awssdk:bom` 2.59.7 (lastUpdated 2026-11-21), `aws-crt` 0.50.0 (2026-11-02), `commons-compress` 1.28.0 (2025-07-29). — [BOM metadata](https://repo1.maven.org/maven2/software/amazon/awssdk/bom/maven-metadata.xml); [aws-crt metadata](https://repo1.maven.org/maven2/software/amazon/awssdk/crt/aws-crt/maven-metadata.xml); [commons-compress metadata](https://repo1.maven.org/maven2/org/apache/commons/commons-compress/maven-metadata.xml)
- Unknown-length streams: "For most use cases, we recommend using the asynchronous client API for streams of unknown size… the SDK handles the stream segmentation into multipart chunks." `AsyncRequestBody.fromInputStream(inputStream, null, executor)` — "'null' indicates that the content length is unknown". This works with both `S3AsyncClient.crtCreate()` and `S3AsyncClient.builder().multipartEnabled(true)`. — [Uploading streams (SDK Java v2)](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/best-practices-s3-uploads.html)
- Sync `RequestBody.fromContentProvider(..)` with unknown length: "the SDK buffers the entire stream in memory to calculate the content length, you can run into memory issues with large streams". Use manual multipart (Create/UploadPart/Complete, Abort on error) if staying synchronous. — [Uploading streams](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/best-practices-s3-uploads.html)
- `AsyncRequestBody.forBlockingInputStream(Long contentLength)` returns `BlockingInputStreamAsyncRequestBody` with `writeInputStream(InputStream)`. — [Uploading streams](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/best-practices-s3-uploads.html)
- Example config: `S3AsyncClient.builder().credentialsProvider(DefaultCredentialsProvider.create()).region(Region.US_EAST_1).multipartEnabled(true).multipartConfiguration(c -> c.minimumPartSizeInBytes(8 * MB))`. — [Transfer Manager guide](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/transfer-manager.html)
- Since SDK 2.30.0, the SDK computes a CRC32 checksum on uploads by default, and S3 validates and stores it. The Transfer Manager does this for multipart too. Downloads validate when `checksumMode(ChecksumMode.ENABLED)` is set, and "the SDK reports a checksum mismatch only on the read that reaches the end of the response stream" (read until -1). — [S3 checksums (SDK Java v2)](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/s3-checksums.html)
- `ChecksumAlgorithm.SHA256` (or others) can be set on `PutObjectRequest` and passed through the Transfer Manager. — [S3 checksums](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/s3-checksums.html)
- Pre-signed URL downloads in the Transfer Manager require the Java-based client: "The AWS CRT-based S3 client… does not currently support this feature." This shows feature differences between the two clients. — [Transfer Manager guide](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/transfer-manager.html)
- The ECS task role grants containers credentials for the APIs in its policies. — [Task definition parameters](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/task_definition_parameters.html)
- `DefaultCredentialsProvider` resolves container credentials through `AWS_CONTAINER_CREDENTIALS_RELATIVE_URI`, which the ECS agent injects. — (not re-fetched this session) [SDK Java v2 credentials provider chain](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/credentials-chain.html)
- `ListObjectsV2` paginator: `s3.listObjectsV2Paginator(req).contents()` iterates all pages automatically. `DeleteObjects` takes `Delete.builder().objects(ObjectIdentifier...)` (≤1,000) and returns per-key `errors()`, which must be checked because HTTP 200 can contain per-key failures. — (not re-fetched this session) [SDK Java v2 pagination](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/pagination.html); [DeleteObjects API](https://docs.aws.amazon.com/AmazonS3/latest/API/API_DeleteObjects.html)

### Inferences
- Suggested stack for Java 25: BOM 2.59.7. Artifacts `s3`, optionally `s3-transfer-manager`, plus `url-connection-client` or `apache-client` for the sync client, so the default Netty pulled in by async is the only HTTP stack. Use the Java-based multipart async client (no native CRT) for upload and download, and a sync `S3Client` for list, delete, and copy. Exclude unused HTTP clients to keep the image small. Build a single shaded or jlink'd image.
- Minimal IAM for the task role: `s3:PutObject`, `s3:GetObject`, `s3:ListBucket` (with prefix condition), `s3:DeleteObject`, and `s3:AbortMultipartUpload` on `arn:aws:s3:::bucket/worlds/*`. Add `kms:GenerateDataKey`/`kms:Decrypt` only if using SSE-KMS.
- Region: ECS sets `AWS_REGION` and `AWS_DEFAULT_REGION` in task containers (verify), but setting `Region.US_EAST_1` explicitly in the builder is deterministic.
- Reuse one client per JVM. Clients are thread-safe and expensive to create. Close them in the shutdown hook after the final upload.
- Java 25 notes: virtual threads work for the scheduling loop and the blocking pipe-writer thread. The `PipedInputStream` → `AsyncRequestBody.fromInputStream(.., null, executor)` pattern needs a dedicated producer thread writing tar entries into the pipe. Size the pipe buffer at ≥1 MiB, because the default 1 KiB is slow.

### Gaps
- Whether ECS injects `AWS_REGION` into Fargate containers was not re-verified this session.
- The 2025-2026 SDK changelog was not reviewed for S3 multipart behavior changes since 2.30. 2.59.7 is simply the newest release on the date checked.

## 7. Archive format in Java: tar.gz (Commons Compress) vs zip (java.util.zip), streaming, integrity

### Takeaway
Use tar plus a compressor, streamed with no temp file: `Files.walk` → `TarArchiveOutputStream` (Commons Compress 1.28.0, POSIX/PAX long-name mode) → `GzipCompressorOutputStream` (or `java.util.zip.GZIPOutputStream`, or zstd via `zstd-jni`) → `DigestOutputStream(SHA-256)` → pipe → S3 async upload with unknown length. tar preserves POSIX permissions and ownership, which matters for the itzg UID 1000 setup, and streams naturally. `java.util.zip.ZipOutputStream` needs no dependency and also streams (it uses data descriptors when sizes are unknown). Zip supports random-access single-file restore but loses Unix permissions unless you set extra fields. Either works. tar.gz matches itzg's default and standard tooling (`tar xzf`).

### Cited Findings
- itzg defaults to tar with `TAR_COMPRESS_METHOD=gzip`. Options include `zstd`, `xz`, `bzip2`, `lzma`, `lzip`, `lzop`. Default `EXCLUDES=*.jar,cache,logs,*.tmp`. — [itzg/docker-mc-backup](https://github.com/itzg/docker-mc-backup)
- The SDK can compute and validate SHA-256 or CRC checksums end-to-end with S3. Defaults are CRC32 on upload, and validation on download needs `ChecksumMode.ENABLED`. — [S3 checksums (SDK Java v2)](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/s3-checksums.html)
- Commons Compress latest is 1.28.0. — [Maven metadata](https://repo1.maven.org/maven2/org/apache/commons/commons-compress/maven-metadata.xml)

### Inferences
- Excludes: `session.lock` (the server holds a lock on it), `logs/`, `cache/`, `*.jar`, `crash-reports/`, `*.tmp`. Include `world/`, `world_nether/`, `world_the_end/` (Bukkit-style layouts only; vanilla keeps the dimensions inside `world/DIM-1`, `DIM1`), `server.properties`, `ops.json`, `whitelist.json`, `banned-*.json`, and `usercache.json`.
- Tar header sizes: Commons Compress `TarArchiveEntry` needs the size up front. A region file must not change while it is read (save-off guarantees that for level files). For player files still written during save-off, read into memory first. They are small.
- Integrity, in layers: (1) the SDK's CRC32 or explicit `ChecksumAlgorithm.SHA256`, verified by S3 on upload; (2) your own SHA-256 of the compressed stream computed with `DigestOutputStream`, stored as object metadata or in `LATEST.json`. Because a multipart upload of unknown length can't know the full hash before starting, store it in a sidecar manifest object or via CopyObject metadata replace after upload. (3) Optionally a manifest entry inside the tar (last entry `MANIFEST.json`) listing each file with size and CRC, so a restore can check that the archive is complete. A truncated tar.gz also fails on gzip trailer CRC and ISIZE checks at end of stream.
- Compression level: Minecraft region files are already zlib-compressed per chunk, so gzip gives modest further gains (often 10-30%). Use a fast level (1-3) or zstd to keep the shutdown backup under the 120 s budget.
- zstd needs a native library (`zstd-jni`). gzip in the JDK needs nothing extra.

### Gaps
- No measured compression ratios or throughput for Minecraft worlds with gzip vs zstd were found. The 10-30% figure is an estimate.

## 8. Restore flow (auto on empty volume, manual chosen snapshot, guard against corrupt archives)

### Takeaway
Run restore as an init container (or the sidecar's "restore" mode) that the server `dependsOn` with condition `SUCCESS`. If `/data/world/level.dat` is missing, it reads `LATEST.json` (or the newest key across `auto/` and `shutdown/`), downloads with checksum validation, extracts into a staging directory, validates, then atomically renames the staging directory into place. If any step fails, it exits non-zero, and the server never starts on an empty or partial world. A manual restore uses an env override (for example `RESTORE_KEY=worlds/x/pre-update/…`) on a one-off task or service update. That restore must force overwrite and first back up the current state.

### Cited Findings
- itzg's `restore-backup` (tar) and `restore-rsync-backup` restore the newest backup "only when SRC_DIR is empty". The documented pattern is a one-shot init container that the server depends on via `service_completed_successfully`. — [itzg/docker-mc-backup](https://github.com/itzg/docker-mc-backup)
- ECS `dependsOn` conditions (`COMPLETE`, `SUCCESS`, `HEALTHY`) with `startTimeout`. If the dependency doesn't reach the desired status, "containerA gives up and not start. This results in the task transitioning to a STOPPED state." — [ContainerDefinition API](https://docs.aws.amazon.com/AmazonECS/latest/APIReference/API_ContainerDefinition.html)
- Download checksum validation fires only when the stream is read to EOF. — [S3 checksums](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/s3-checksums.html)
- ECS-managed EBS can be created from a snapshot at launch (an alternative restore path), with `volumeInitializationRate` for predictable hydration. — [ECS EBS volumes](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/ebs-volumes.html)

### Inferences
- Watch `startTimeout` on Fargate (2-120 s per the API doc). If restore is a dependency of a container with a startTimeout, the download and extract must finish within it, or the dependent container may give up. Either leave startTimeout unset on the restore relationship (verify the default behavior) or keep world size small. This interaction should be tested.
- Guards against corrupt or partial archives:
  1. Only consider objects referenced by `LATEST.json`, which is written after a verified upload, or objects whose metadata says `complete=true`.
  2. Validate the S3 checksum (`ChecksumMode.ENABLED`, read to EOF) and compare the SHA-256 against the manifest.
  3. Fully decompress and untar to `/data/.restore-tmp`. The gzip trailer CRC must pass, and `level.dat` must exist and parse as NBT (gzip header check at least). The file count and bytes must match the manifest.
  4. Reject path traversal (`..`, absolute paths, symlinks out of the tree) when extracting.
  5. Atomic swap: `Files.move(tmp, /data/world, ATOMIC_MOVE)` on the same filesystem.
  6. If the newest snapshot fails validation, fall back to the next newest. There are 4 auto plus shutdown and pre-update copies to try. Alert via logs or SNS.
- Never let a shutdown or periodic backup from a task whose restore failed or whose server never became healthy overwrite good history. Retention pruning should also skip deletions when the new snapshot is suspiciously small (for example under 50% of the previous size) and log a warning.
- On EFS the restore is mostly manual, because the volume persists. On ephemeral storage it runs on every boot, so S3 download time is on the startup critical path. At 1 GB that is roughly tens of seconds (estimate; see section 1 gaps).

### Gaps
- No AWS documentation was found on the default `startTimeout` behavior when unset on Fargate for long-running init containers. This needs testing.

## 9. How existing projects do this (itzg/docker-mc-backup, doctorray117/minecraft-ondemand)

### Takeaway
itzg/docker-mc-backup is the de facto sidecar backup tool. It runs as a separate container sharing `/data` read-only, coordinates via RCON (save-off/save-all/save-on), and offers tar, rsync, restic, or rclone with interval or cron scheduling and age- or count-based pruning. minecraft-ondemand keeps the world on EFS and has **no real backup system**. It uses on-demand DataSync tasks between EFS and S3 mainly to edit config files, and suggests S3 versioning.

### Cited Findings
- itzg: `BACKUP_METHOD` tar (default), rsync, restic, rclone. For restic, `RESTIC_REPOSITORY` and `RESTIC_PASSWORD` are required, `PRUNE_RESTIC_RETENTION` defaults to `--keep-within 7d`, and S3 works as a restic backend. rclone creates a tar locally, then moves it to `RCLONE_REMOTE`. Interval, cron, and pause-if-no-players options. `backup now` via exec. — [itzg/docker-mc-backup](https://github.com/itzg/docker-mc-backup)
- itzg pruning: `PRUNE_BACKUPS_DAYS=7` default; `PRUNE_BACKUPS_COUNT` for tar/rsync only. — [itzg/docker-mc-backup](https://github.com/itzg/docker-mc-backup)
- minecraft-ondemand: world on EFS. DataSync tasks `minecraft-efs-to-s3` and `minecraft-s3-to-efs` run on demand, not on a schedule, and are aimed at files like `server.properties`, `ops.json`, `whitelist.json`. The author advises unchecking "Copy Ownership/Permissions". The page does not clearly describe backing up world data through DataSync. — [minecraft-ondemand](https://github.com/doctorray117/minecraft-ondemand)
- minecraft-ondemand cost: ~$1.50/month for 20 h of play on Fargate Spot, with Route 53 ~$0.50/mo. The watchdog scales the service to 0 after `SHUTDOWNMIN` (default 20) minutes with no players. — [minecraft-ondemand](https://github.com/doctorray117/minecraft-ondemand)

### Inferences
- Writing the backup in Java 25 essentially reimplements itzg's tar plus count-prune mode with direct S3 streaming. The advantage is no local `/backups` staging volume, which itzg's tar and rclone methods require. An alternative is to run itzg's image unmodified with `BACKUP_METHOD=restic` against an S3 repo. restic gives deduplicated incremental snapshots, which is very efficient for region files that change little, at the cost of a restic password and repository to manage. Java-native retention ("last 4") would then be `restic forget --keep-last 4 --prune`.
- minecraft-ondemand's watchdog and scale-to-zero pattern fits the "final backup on shutdown" requirement. When the watchdog sets desiredCount=0, ECS sends SIGTERM, and the sidecar's shutdown backup runs.

### Gaps
- I did not check whether minecraft-ondemand forks or issues added scheduled world backups. Only the main README was reviewed.
- itzg/docker-mc-backup's "rclone" with S3 and its restic-on-S3 behavior were not tested.
