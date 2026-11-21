# Existing open-source projects for hosting Minecraft Java on AWS (ECS/Fargate/EC2; CDK/Terraform/CloudFormation)

Research date: 2026-11-21. Repo metadata (stars, last push, license, issue lists) came from the GitHub API at that date. The design target: a TypeScript CDK construct for a scheduled, whitelisted, auto-updating, S3-backed vanilla server on ECS for 6-8 players in us-east-1, with no domain.

## doctorray117/minecraft-ondemand: architecture, cost claims, known issues, maintenance, and what transfers without a domain

### Takeaway
minecraft-ondemand is the reference design that most later projects copy (1.8k stars, Apache-2.0). Its parts are a Fargate service kept at desiredCount 0, a Lambda triggered by Route 53 query logs that sets it to 1, a watchdog sidecar that UPSERTs an A record and scales back to 0 when idle, and EFS for the world. It has been effectively unmaintained since August 2023, and its known problems are EFS chunk-load slowness, DNS bots triggering starts, a crude idle check, and no answer to the IPv4 charge. Without a domain, the Route 53 trigger and the DNS record do not transfer. The watchdog/sidecar pattern, desiredCount 0/1 toggling, SIGTERM handling, and the CDK layout do.

### Cited Findings
**Architecture**
- Flow: the player's client does a DNS lookup. The query is logged by Route 53 on the public hosted zone, CloudWatch Logs invokes a Lambda that sets the ECS service's desired count to 1, and Fargate launches two containers, Minecraft and a watchdog. The watchdog updates the DNS record to the new IP and optionally notifies through Twilio and/or SNS. It sets desired count to 0 after 10 minutes with no connection, or 20 minutes after the last client disconnects. — [README](https://github.com/doctorray117/minecraft-ondemand)
- Requirement: "Domain name with public DNS served from Route 53. Does not need to be registered through Route 53." — [README](https://github.com/doctorray117/minecraft-ondemand)
- "Route 53 will only ship its logs to us-east-1", so the trigger Lambda must be in us-east-1 even if the server runs elsewhere. — [README](https://github.com/doctorray117/minecraft-ondemand)
- The CDK version (in `/cdk`, aws-cdk-lib ^2.89.0) creates a VPC with `natGateways: 0`, an EFS file system with `RemovalPolicy.SNAPSHOT` and an Access Point, a cluster with `enableFargateCapacityProviders`, and a FargateService with `desiredCount: 0`, `assignPublicIp: true`, a FARGATE or FARGATE_SPOT capacity provider (config flag), and `platformVersion: LATEST`. It also creates a separate "domain stack" that adds a delegated subdomain hosted zone plus an NS record in the root zone. — [cdk/lib/minecraft-stack.ts](https://github.com/doctorray117/minecraft-ondemand/blob/main/cdk/lib/minecraft-stack.ts), [cdk/README](https://github.com/doctorray117/minecraft-ondemand/tree/main/cdk)
- How the watchdog finds its IP: it reads the task ARN from `ECS_CONTAINER_METADATA_URI_V4`, calls `ecs describe-tasks` to get the ENI and `ec2 describe-network-interfaces` to get the public IP, then UPSERTs an A record with TTL 30. — [watchdog.sh](https://github.com/doctorray117/minecraft-ondemand/blob/main/minecraft-ecsfargate-watchdog/watchdog.sh)
- Idle detection: it greps `netstat` for ESTABLISHED TCP connections on :25565 once a minute, and treats RCON port 25575 LISTEN as "ready". On SIGTERM it sets the desired count to 0. The Minecraft container is marked non-essential, so the watchdog owns shutdown. — [watchdog.sh](https://github.com/doctorray117/minecraft-ondemand/blob/main/minecraft-ecsfargate-watchdog/watchdog.sh); [README](https://github.com/doctorray117/minecraft-ondemand)
- File access: either mount EFS from an EC2 instance, or use AWS DataSync EFS<->S3 tasks to edit `server.properties`, `whitelist.json` and similar files. Issue #56 says the DataSync instructions are outdated. — [README](https://github.com/doctorray117/minecraft-ondemand); [Issue #56](https://github.com/doctorray117/minecraft-ondemand/issues/56)

**Cost claims**
- "$0.50 per month for DNS zones, $0.0149 per hour for Fargate Spot or $0.049 per hour for regular Fargate... $1.50 / month for 20 hours of play." These rates are for a small task (the $0.049 figure matches 1 vCPU/2 GB). — [README](https://github.com/doctorray117/minecraft-ondemand)
- PR #61 cut the cost to one hosted zone ($0.50/month) from the two that the CDK version creates. — [PR #61](https://github.com/doctorray117/minecraft-ondemand/pull/61)
- These claims predate the public IPv4 charge. Issue #68 (October 2023), "IPv4 new charge in February mitigation", has no maintainer answer. — [Issue #68](https://github.com/doctorray117/minecraft-ondemand/issues/68)

**Known issues (GitHub)**
- #26 "extremely slow chunk loading (Maybe due to EFS?)" is still open. A user reports that on any new task, "heading to/from Nether into unloaded chunks really shows the slow performance (about 8 seconds to load all chunks)". Another user proposes copying the world to local disk at start and back at stop, "you'd likely be able to ditch EFS all-together and use S3 instead". — [Issue #26](https://github.com/doctorray117/minecraft-ondemand/issues/26)
- #28 "high lag/low TPS" with 4 vCPU/8 GB: the reply says to also set the JVM memory (itzg `MEMORY`), not just the task size. One user runs 4 vCPU, 8 GB RAM and a 6 GB JVM "like a charm". Issue #21 notes that memory "defaults to 1G unless env variable is set". — [Issue #28](https://github.com/doctorray117/minecraft-ondemand/issues/28); [Issue #21](https://github.com/doctorray117/minecraft-ondemand/issues/21)
- #45: "DNS record is constantly spammed so the server is always running", so the server went up and down "like a yo yo". PR #61 narrows the log filter to the `_minecraft._tcp.<sub>.<domain>` SRV lookup that only Minecraft clients make. — [Issue #45](https://github.com/doctorray117/minecraft-ondemand/issues/45); [PR #61](https://github.com/doctorray117/minecraft-ondemand/pull/61)
- #73: the `session.lock` file means two tasks cannot share the world. This matters during deployments and overlapping starts. — [Issue #73](https://github.com/doctorray117/minecraft-ondemand/issues/73)
- #80 (March 2026, open PR): the watchdog's 10-minute port-listen timeout ignores `STARTUPMIN`, so slow-starting servers get killed before they listen. — [PR #80](https://github.com/doctorray117/minecraft-ondemand/pull/80)
- #74: ResourceInitializationError with Fargate platform 1.3.0 to 1.4.0. #43/#57: the watchdog image failed on Arm64 until it was built for an amd64 target. #66: NodeJS 12 Lambda runtime end-of-life. #79: an unmerged PR to bump CDK from 2.89 to 2.200 because of Lambda runtime deprecation warnings. — [Issue list](https://github.com/doctorray117/minecraft-ondemand/issues?q=is%3Aissue)
- #25 and the CDK README: `cdk destroy` fails unless the A record is manually reset to 192.168.1.1. — [Issue #25](https://github.com/doctorray117/minecraft-ondemand/issues/25); [cdk/README](https://github.com/doctorray117/minecraft-ondemand/tree/main/cdk)
- #30: restarting to pick up config changes means stopping the task by hand in the console. — [Issue #30](https://github.com/doctorray117/minecraft-ondemand/issues/30)

**Maintenance status**
- Last commit 2023-08-04. 30 open issues/PRs. Recent PRs (2025-2026) sit unmerged or were closed without merge. Not archived. Forks are still being created through November 2026 (e.g. sethbrad, thrasher, sargon2), but none has gained traction (0 stars each). — GitHub API ([repo](https://github.com/doctorray117/minecraft-ondemand), [forks](https://github.com/doctorray117/minecraft-ondemand/forks))

### Inferences
- **Does not transfer without a domain:** the Route 53 query-log trigger (needs an authoritative public hosted zone) and the A-record UPSERT. Our "scheduled" requirement (EventBridge Scheduler setting desiredCount 1 or 0) replaces the DNS trigger entirely, and it removes the bot-triggered start problem (#45) and the us-east-1 log constraint.
- **Transfers:**
  - desiredCount 0/1 toggling on a FargateService.
  - A sidecar or in-task logic that discovers the public IP through metadata, DescribeTasks and DescribeNetworkInterfaces. Without DNS, it can publish the IP to SSM Parameter Store, Discord, SNS, or a stack output instead.
  - Trapping SIGTERM so the service gets zeroed (important on Fargate Spot).
  - A CDK VPC with `natGateways: 0` and a public subnet.
  - Setting the JVM `MEMORY` explicitly.
- **Fix the weak spots:**
  - Detect players with the server-list ping or RCON `list`, not netstat ESTABLISHED, which port scanners also create.
  - Make the boot timeout configurable.
  - Use deployment settings that never run two tasks at once.
  - Replace EFS with an S3 restore-on-start and save-on-stop pattern, which matches our S3 requirement and #26's suggestion.

### Gaps
- No measured cold-start time (task launch to joinable) is published in the repo or issues for vanilla on Fargate.
- No issue documents actual world corruption from abrupt stops. The SIGTERM handling exists, but nobody reports on how well it works.
- I could not load the r/aws thread about this project (https://www.reddit.com/r/aws/comments/pjazg7/), because the mirror failed to render. Search snippets say a commenter puts minimum standard Fargate at about 5 cents/hour and compares it with a t4g.small EC2 at about a third of the Fargate estimate, but I could not verify this first-hand.

## mw2000/mcserver-cdk: confirm state

### Takeaway
Confirmed as previously reviewed. It is a tiny (1 star), unlicensed, abandoned (last commit 2023-09-26) CDK app with ECS on a c5.large EC2, the `itzg/minecraft-server` image, no volume or persistence, and an API Gateway POST `/toggle` with no authorizer. Use it as a minimal reference only.

### Cited Findings
- README: "a very simple EC2 with ECS design... a lambda with an api gateway to toggle the server on and off... {{ApiUrl}}/toggle. The server IP needs to be fetched from the running task, as its not static." — [README](https://github.com/mw2000/mcserver-cdk)
- Stack code: `InstanceClass.C5, InstanceSize.LARGE`, `ContainerImage.fromRegistry('itzg/minecraft-server')`, `EULA: 'TRUE'`, port 25565 open to `Peer.anyIpv4()`, `desiredCount: 1`, and `toggleResource.addMethod('POST', new apigateway.LambdaIntegration(toggleLambda))` with no authorizer. I found no EFS, volume or S3 references. — [lib/mcserver-cdk-stack.ts](https://github.com/mw2000/mcserver-cdk/blob/main/lib/mcserver-cdk-stack.ts)
- No license file (GitHub reports null). 0 open issues. Includes GitHub Actions CI/CD workflows (`.github/workflows/main.yml`, `lint.yml`). — GitHub API ([repo](https://github.com/mw2000/mcserver-cdk))

### Inferences
- Only the GitHub Actions CDK deploy workflow idea is worth borrowing. Because it has no license, its code should not be copied verbatim.

### Gaps
- None material.

## Other notable projects: compute, address, start/stop, persistence/backups, whitelist, updates, cost, license, last commit

### Takeaway
There are two main families. Fargate with an EFS-backed DNS on-demand design (doctorray117 clones: schuettc, cbrgm, bendoerr) needs a Route 53 domain. EC2 or Spot designs (vatertime CloudFormation, MineCloud CDK, darrelldavis Terraform) rely on EFS or S3 sync and are cheaper per hour. Only darrelldavis (periodic EC2-to-S3 sync) and MineCloud (S3 backups) use S3 for persistence, and none combines Fargate, S3 restore/save, schedules and a whitelist. The best-maintained references in 2026 are vatertime/minecraft-spot-pricing (updated October 2026), bendoerr's Terraform fargate-on-demand and custodian sidecar (November 2026), and cbrgm (November 2026).

### Cited Findings

**vatertime/minecraft-spot-pricing (CloudFormation; MIT; 144 stars; last commit 2026-10-20)**
- **Compute:** an ASG of one EC2 instance (Spot or On-Demand) that joins an ECS cluster and runs `itzg/docker-minecraft-server`. With InstanceType blank, AWS picks the cheapest non-burstable instance with at least 4096 MiB and 2 vCPUs (about c6a.large). — [README](https://github.com/vatertime/minecraft-spot-pricing)
- **Start/stop:** update the stack parameter `ServerState` Running/Stopped, which scales the ASG between 1 and 0. A CLI script is provided. — [README](https://github.com/vatertime/minecraft-spot-pricing)
- **Address:** "Every time your Minecraft server starts it'll have a new public IP." With an optional HostedZoneId and RecordName, a Lambda updates the record on launch. A subdomain zone costs about $0.50/month, "cheaper than keeping an Elastic IP around while the server is stopped." — [README](https://github.com/vatertime/minecraft-spot-pricing)
- **Persistence/backups:** EFS, retained on stack delete. AWS Backup takes daily EFS backups with 35-day retention by default. — [README](https://github.com/vatertime/minecraft-spot-pricing)
- **Spot handling:** it "uses [the two-minute warning] to stop the Minecraft server cleanly"; "in the rare case... you might lose up to 5 minutes of gameplay". — [README](https://github.com/vatertime/minecraft-spot-pricing)
- **Whitelist and versions:** README guidance says "Whitelist (... without it anyone on the internet who finds your server can join) and MinecraftVersion (... left blank, the server upgrades your world to every new release when it restarts, which cannot be undone and can break mods)." The update path for "latest" is to restart the container. Pinned versions are changed by a stack update. — [README](https://github.com/vatertime/minecraft-spot-pricing)
- **Cost (October 2026, us-east-2):**
  - EC2 running nonstop on Spot: about $30-35/month on the default instance, or $15-20 on a t3.medium.
  - Public IPv4: $0.005/hour (about $3.65/month while running).
  - EBS root volume: 30 GiB gp3, about $2.40/month while running.
  - EFS: $0.30/GB-month Standard. AWS Backup: $0.05/GB-month.
  - Egress: $0.09/GB after the first 100 GB free.
  - Stopped: "usually well under $1 a month." — [README](https://github.com/vatertime/minecraft-spot-pricing)
- **Pitfall:** the stack gets stuck in CREATE_IN_PROGRESS when the Spot price or instance type is unavailable, because the ASG never launches an instance and the ECS service has nowhere to place the task. — [README](https://github.com/vatertime/minecraft-spot-pricing)
- **Maintenance:** in October 2026, a burst of commits ported upstream Factorio template changes (Launch Template, flexible instance selection, EFS retention) and "Fix memory sizing, clean stops, whitelist and cost guidance". — [commits](https://github.com/vatertime/minecraft-spot-pricing/commits)

**darrelldavis/terraform-aws-minecraft (Terraform; MIT; 89 stars; last commit 2020-05-13, repo pushed 2024-07)**
- One EC2 instance (default t2.medium), not containerised. It downloads the server from Mojang (`mc_version` default latest) and syncs the game folder to S3 every `mc_backup_freq` (default 5 minutes). On a new deploy with an existing `bucket_name`, it syncs the bucket down before starting. — [README](https://github.com/darrelldavis/terraform-aws-minecraft)
- The address is the instance public IP. `allowed_cidrs` defaults to 0.0.0.0/0. It has no start/stop automation and no whitelist support. — [README](https://github.com/darrelldavis/terraform-aws-minecraft)
- Effectively unmaintained: only one open issue, from 2021. — GitHub API ([repo](https://github.com/darrelldavis/terraform-aws-minecraft))

**VeriorPies/MineCloud (CDK TypeScript; MIT; 312 stars; last push 2025-05-26)**
- EC2 Spot (t2.large in the example) for Minecraft, Factorio, Terraria and others. A Discord bot handles `mc_start`, `mc_stop`, `mc_restart`, `mc_backup` and `mc_backup_download`, and the IP is posted to Discord after start. It shuts down automatically and backs up "when no one is online". Backups go to S3 (default max 3). — [README](https://github.com/VeriorPies/MineCloud)
- Cost claim: about $0.70/month for 20 hours of play (t2.large Spot about $0.035/hour). This predates or omits the IPv4 charge. — [README](https://github.com/VeriorPies/MineCloud)
- Open issues:
  - #85 (January 2026) "Lambda function URLs forbidden error".
  - #69 "How can the spot instance request issue be resolved?"
  - Repeated PRs (#78-81) fixing "nodejs14.x is no longer supported".
  - A DNS record feature was added later (#68/#70). — [Issues](https://github.com/VeriorPies/MineCloud/issues?q=is%3Aissue)

**cbrgm/cdk-on-demand-minecraft-server (CDK Go; Apache-2.0; 17 stars; last push 2026-11-20)**
- Fargate, EFS (optional `ECS_ENABLE_PERSISTENCE`), and a watchdog using the doctorray117 pattern. It requires a Route 53 domain and hosted zone. Defaults are 4 vCPU/8 GB, `STARTUP_MIN` 10, `SHUTDOWN_MIN` 20, `MINECRAFT_VERSION` LATEST, and whitelist variables passed to itzg (`MINECRAFT_ENABLE_WHITELIST`, `MINECRAFT_WHITELIST`, `MINECRAFT_OVERRIDE_WHITELIST`). — [README](https://github.com/cbrgm/cdk-on-demand-minecraft-server)
- Cost: "Fargate $0.04048/vCPU-hour, $0.004445/GB-hour... 4 vCPU/8 GB: $0.19748/hour; 24 hours/month: $4.74", plus EFS. Disclaimer: "There are certainly cheaper options for running a Minecraft server." — [README](https://github.com/cbrgm/cdk-on-demand-minecraft-server)

**schuettc/cdk-minecraft (CDK TypeScript; Apache-2.0; 2 stars; last push 2026-10-30)**
- A port of doctorray117: Fargate (FARGATE capacity provider, `desiredCount: 0`, `assignPublicIp: true`, public subnets), a Route 53 query-log Lambda trigger, and a watchdog sidecar. A domain is required. — [README](https://github.com/schuettc/cdk-minecraft)

**bendoerr-terraform-modules/terraform-aws-fargate-on-demand and its minecraft-custodian sidecar (Terraform plus a Go sidecar; MIT; last push 2026-11-16 and 2026-11-15)**
- A monorepo of modules: a `launcher` Lambda (DNS query-log trigger, scale to zero), `persistence`, `dns-record`, and `notice-discord`/`notice-github`, tested with terratest. Claimed cost is "around $1.50 for 20 hours of uptime". — [README](https://github.com/bendoerr-terraform-modules/terraform-aws-fargate-on-demand)
- The custodian sidecar hardens the doctorray117 watchdog:
  - **Exclusive start gate:** it waits until no other task for the service is in PROVISIONING, PENDING, ACTIVATING, RUNNING, DEACTIVATING or STOPPING, and the Minecraft container `dependsOn` the custodian being HEALTHY. "two servers never share one world."
  - **Player detection:** uses the Minecraft status ping for the `online` player count.
  - **Cleanup ordering:** "cost first — a Spot SIGTERM leaves ≤120 s": reap (desiredCount 0), then park DNS, then emit stop.
  - **Timeouts:** both containers use `stopTimeout = 120` (Fargate maximum) so Paper's save fits. The service uses `deployment_maximum_percent = 100` and `minimum_healthy_percent = 0`.
  - **Backstop:** "the module-side cost alarm is the backstop" if the sidecar cannot reap.
  - **IAM:** least privilege, with `ec2:DescribeNetworkInterfaces`, `route53:ChangeResourceRecordSets`, `ecs:UpdateService`, `ecs:DescribeTasks`, `ecs:ListTasks` and `sns:Publish`. — [custodian README](https://github.com/bendoerr-terraform-modules/terraform-aws-fargate-on-demand-minecraft-custodian)

**mlops-club/awscdk-minecraft (CDK Python on PyPI; license listed as MPL 2.0 in README, "other" on GitHub; 20 stars; last push 2023-11-17)**
- A "Minecraft-server-hosting Platform as a Service": a Cognito-hosted login UI where you start a server, get the IP and connect. — [README](https://github.com/mlops-club/awscdk-minecraft)

**engineal/aws-cdk-minecraft (CDK TS library; Apache-2.0; 2 stars; last push 2023-01-25)**
- `JavaWorld` and Bedrock constructs on ECS, with automatic suspend when idle, backups with retention, modpacks, CloudWatch, and an optional SFTP sidecar (atmoz/sftp). It requires `dns: { hostName, hostedZone }`. The npm package `@engineal/aws-cdk-minecraft` returned "Not found" from the npm registry. — [README](https://github.com/engineal/aws-cdk-minecraft); npm registry lookup

**AWS for Games blog (AWS official)**
- "Cost optimize your Minecraft Java EC2 Server" (about February 2025) automatically stops an EC2 server during inactivity (the default described is 15 minutes empty) and is installed through SSM Run Command. Its companion post is "Setting up a Minecraft Java server on Amazon EC2". No ECS/Fargate guidance. — [AWS blog](https://aws.amazon.com/blogs/gametech/cost-optimize-your-minecraft-java-ec2-server); [setup post](https://aws.amazon.com/blogs/gametech/setting-up-a-minecraft-java-server-on-amazon-ec2)

**dev.to "I Built an On-Demand Minecraft Host on AWS Fargate..." (Eusebio Resende, 2025-12-27)**
- Fargate ARM64 (Graviton) tasks with public IPs and no load balancer. Route 53 records use TTL 60. EFS Access Points per server. A watchdog Lambda uses the server-list ping and shuts down after 10 minutes at zero players, retrying on ping failure. — [dev.to](https://dev.to/eresende/i-built-an-on-demand-minecraft-host-on-aws-fargate-to-stop-paying-monthly-fees-4cl7)
- Startup is about 50-90 seconds to joinable for light servers and 3-4 minutes for heavy modpacks. — [dev.to](https://dev.to/eresende/i-built-an-on-demand-minecraft-host-on-aws-fargate-to-stop-paying-monthly-fees-4cl7)
- Lessons:
  - Pulling a roughly 1 GB image was slow, which led to pre-baked "golden images" per version.
  - It hit the 500-resource CloudFormation limit and split into 7 stacks.
  - An SFTP sidecar with ephemeral credentials handles file access.
  - Kinesis was too costly for logs, so they used CloudWatch Logs.
  - EFS Bursting is fine at small scale, and Provisioned throughput is "cost-prohibitive". — [dev.to](https://dev.to/eresende/i-built-an-on-demand-minecraft-host-on-aws-fargate-to-stop-paying-monthly-fees-4cl7)

**itzg/docker-minecraft-server (the image almost every project uses; Apache-2.0; 14.5k stars; commit 2026-11-21, actively maintained)**
- Whitelist: `WHITELIST` (usernames/UUIDs, comma- or newline-separated) or `WHITELIST_FILE`, and setting either enables whitelisting. `ENFORCE_WHITELIST=true` applies changes immediately. `EXISTING_WHITELIST_FILE` can be SKIP, SYNCHRONIZE, MERGE, or SYNC_FILE_MERGE_LIST (the default). OPS work the same way. Names must be Java profile names, "not Xbox gamertags". — [itzg docs: server properties](https://docker-minecraft-server.readthedocs.io/en/latest/configuration/server-properties/)

**Other repos found but minor (0-17 stars):** willoropeza/minecraft (CDK Fargate, 2026-10), czantoine/Yris-ops minecraft-server-aws-ecs-fargate (Terraform Fargate, 2025-01), ShotaroMatsuya/minecraft-server-automation (Terraform Fargate, 2026-11), g-otn/GameServerEC2Discord (Terraform EC2 Spot plus Discord, 2025-08), gerhalt/mining-camp (Spot plus S3 backup/restore, 2021-09), Lemmons/minecraft-spot (Terraform Spot, 2022-12), d10n/minecraft-on-demand-lambda (2023-05). — GitHub search API

### Inferences
- No surveyed project combines Fargate, S3 restore-on-start and save-on-stop (no EFS), EventBridge schedules, and no domain. That is the gap our construct fills. darrelldavis's 5-minute S3 sync and MineCloud's S3 backups are the closest prior art for S3 persistence, but both run on EC2.
- The common choice for addressing without a domain is to accept a changing IP and publish it (Discord in MineCloud, stack output in mw2000, console in vatertime). An Elastic IP gives a stable address but bills while idle: vatertime notes a $0.50 hosted zone is cheaper than an idle EIP. An EIP can only be attached on EC2; Fargate tasks get an auto-assigned public IP.
- Leaving the version on LATEST auto-upgrades the world irreversibly (vatertime). An auto-updating construct should therefore take an S3 snapshot before any version change.

### Gaps
- No project publishes measured Fargate cold-start for vanilla, apart from the dev.to post (50-90 seconds, ARM64, pre-baked image).
- MineCloud's backup consistency mechanism (whether it uses `save-off`/`save-all`) was not checked in source.

## Common pitfalls reported

### Takeaway
The recurring pitfalls are:
- EFS latency on chunk loading.
- Bots or DNS checkers triggering on-demand starts.
- Idle detection fooled by scanners, or killing slow boots.
- Two tasks contending for `session.lock`.
- The IP changing on every start.
- Spot capacity or interruption.
- JVM memory left at the default 1 GB.
- Deprecated Lambda runtimes breaking stale CDK apps.
- `cdk destroy` failing on DNS records left behind.
- The post-February 2024 public IPv4 charge, which invalidates most older "$1/month" claims.

### Cited Findings
- **EFS slow chunk loading on fresh tasks** (about 8 seconds when changing dimensions). — [ondemand #26](https://github.com/doctorray117/minecraft-ondemand/issues/26). EFS Bursting is adequate at small scale and Provisioned is cost-prohibitive. — [dev.to](https://dev.to/eresende/i-built-an-on-demand-minecraft-host-on-aws-fargate-to-stop-paying-monthly-fees-4cl7)
- **Low TPS from JVM memory not set** (the itzg default was 1 GB at the time). — [#28](https://github.com/doctorray117/minecraft-ondemand/issues/28), [#21](https://github.com/doctorray117/minecraft-ondemand/issues/21)
- **Spurious starts from DNS scanners.** — [#45](https://github.com/doctorray117/minecraft-ondemand/issues/45)
- **The watchdog kills a server that is slow to open its port.** — [#80](https://github.com/doctorray117/minecraft-ondemand/pull/80)
- **Concurrent tasks and `session.lock`:** the mitigation is a start gate plus max 100% / min 0% deployment. — [#73](https://github.com/doctorray117/minecraft-ondemand/issues/73); [custodian](https://github.com/bendoerr-terraform-modules/terraform-aws-fargate-on-demand-minecraft-custodian)
- **Spot interruption:** there is a 2-minute warning, Fargate `stopTimeout` maxes at 120 seconds, and up to 5 minutes of play can be lost if the stop isn't clean. — [vatertime](https://github.com/vatertime/minecraft-spot-pricing); [custodian](https://github.com/bendoerr-terraform-modules/terraform-aws-fargate-on-demand-minecraft-custodian)
- **EC2 Spot capacity:** the stack can hang when no capacity is available at the chosen price or type. — [vatertime](https://github.com/vatertime/minecraft-spot-pricing); [MineCloud #69](https://github.com/VeriorPies/MineCloud/issues/69)
- **IP changes on each start.** — [vatertime](https://github.com/vatertime/minecraft-spot-pricing); [mw2000](https://github.com/mw2000/mcserver-cdk); [ondemand #78](https://github.com/doctorray117/minecraft-ondemand/issues/78)
- **Public IPv4 charge:** $0.005/hour while running. — [vatertime](https://github.com/vatertime/minecraft-spot-pricing); unaddressed in [ondemand #68](https://github.com/doctorray117/minecraft-ondemand/issues/68)
- **Lambda runtime deprecation breaks deploys of stale CDK apps** (Node 12 and Node 14). — [ondemand #66](https://github.com/doctorray117/minecraft-ondemand/issues/66); [MineCloud #78-81](https://github.com/VeriorPies/MineCloud/pulls?q=is%3Apr+nodejs14)
- **`cdk destroy` blocked by a modified A record.** — [ondemand #25](https://github.com/doctorray117/minecraft-ondemand/issues/25)
- **Arm64 image builds:** an M1-built watchdog image failed on x86 Fargate. — [#43](https://github.com/doctorray117/minecraft-ondemand/issues/43), [#57](https://github.com/doctorray117/minecraft-ondemand/issues/57)
- **Image pull cold start** (about 1 GB images). — [dev.to](https://dev.to/eresende/i-built-an-on-demand-minecraft-host-on-aws-fargate-to-stop-paying-monthly-fees-4cl7)
- **Irreversible world upgrade** when the version is unpinned. — [vatertime](https://github.com/vatertime/minecraft-spot-pricing)
- **NAT gateway avoidance:** every Fargate project uses public subnets with `assignPublicIp: true` and `natGateways: 0`. — [ondemand CDK](https://github.com/doctorray117/minecraft-ondemand/blob/main/cdk/lib/minecraft-stack.ts); [schuettc](https://github.com/schuettc/cdk-minecraft)
- **Route 53 query log group grows forever:** the README advises setting retention. — [ondemand README](https://github.com/doctorray117/minecraft-ondemand)
- **Egress:** $0.09/GB, but the first 100 GB/month are free, which a small server rarely exceeds. — [vatertime](https://github.com/vatertime/minecraft-spot-pricing)

### Inferences
- For 6-8 players on a schedule, these sources suggest a construct design that:
  - Keeps `natGateways: 0` with a public subnet and public IP, and budgets about $0.005/hour for IPv4.
  - Sets CloudWatch log retention.
  - Pins the Lambda runtime to a current Node LTS.
  - Sets JVM `MEMORY` to about 75% of task memory.
  - Uses the status ping or RCON for player counts.
  - Uses `stopTimeout` 120 seconds plus RCON `save-all` before uploading to S3.
  - Enforces a single task (max 100% / min 0%).
  - Adds a billing or "task running too long" alarm as a backstop.
- Approximate Fargate cost per hour from cbrgm's quoted rates:
  - 2 vCPU/4 GB comes to about $0.099/hour, plus $0.005 IPv4, so about $0.104/hour. At 40 hours/month that is roughly $4.2.
  - Treat this as an estimate. The rates are from a README "as of 2024", not re-verified against the AWS price list here.

### Gaps
- No reports of world corruption specifically from abrupt Fargate stops. The risk is inferred from Spot and stopTimeout discussions, not documented incidents.
- I found no discussion of the 2024 IPv4 charge on r/admincraft for AWS, and searches did not surface a relevant thread.
- Fargate Spot interruption frequency for these workloads is not reported anywhere I found.

## Construct Hub / reusable published constructs

### Takeaway
Nothing reusable and maintained exists on npm or Construct Hub for Minecraft. The few published libraries are stale pre-1.0 or Python-only, so we are not duplicating an existing maintained construct. Reuse generic pieces (aws-cdk-lib ECS, S3, EventBridge Scheduler, and the itzg image) instead.

### Cited Findings
- `cdk-minecraft-server` on npm: version 0.0.4, last modified 2022-07-15, described as "still a work in progress and pre 1.0" (Weasledorf-Inc, Apache-2.0, repo pushed 2024-09). — [npm registry](https://registry.npmjs.org/cdk-minecraft-server); [GitHub](https://github.com/Weasledorf-Inc/cdk-minecraft-server)
- `@engineal/aws-cdk-minecraft`: the repo README advertises an npm package, but the npm registry returns "Not found". The repo was last pushed 2023-01. — [GitHub](https://github.com/engineal/aws-cdk-minecraft)
- `awscdk-minecraft` (PyPI, Python, a full PaaS stack rather than a granular construct), last push 2023-11. — [GitHub](https://github.com/mlops-club/awscdk-minecraft)
- The npm keyword searches "minecraft"+"cdk" and "minecraft"+"aws" returned no other Minecraft CDK construct packages. — npm registry search API
- The Construct Hub search page (constructs.dev/search?q=minecraft) is rendered client-side and did not return results through fetch. — [constructs.dev](https://constructs.dev/search?q=minecraft)

### Inferences
- A well-tested TypeScript construct with a jsii-compatible API would be novel. Avoid hard dependencies on the stale packages above. The bendoerr custodian design (Go sidecar, MIT) is the most robust watchdog logic to emulate, adapted to publish the IP somewhere other than Route 53.

### Gaps
- I could not enumerate Construct Hub results directly. A manual browser check of constructs.dev for "minecraft" or "game server" is recommended to confirm that nothing newer exists.
