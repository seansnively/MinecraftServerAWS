# Scheduling, Manual Controls, and Network Access Control for a Small Minecraft Java Server on ECS (us-east-1, US Eastern)

## 1. EventBridge Scheduler: syntax, timezone/DST, universal targets, flexible windows, pricing, CDK, limits, midnight-crossing windows

### Takeaway
EventBridge Scheduler is a good fit. It accepts a six-field cron expression evaluated in an IANA timezone (`America/New_York`), adjusts for DST automatically, and can call ECS `UpdateService` (or Auto Scaling `SetDesiredCapacity`) directly through a universal target, so no Lambda is needed. A handful of schedules costs nothing (the free tier is 14M invocations/month). The CDK L2 constructs (`aws-cdk-lib/aws-scheduler` and `aws-cdk-lib/aws-scheduler-targets`) went GA in April 2025 and are stable, not alpha. A window that crosses midnight is just two independent schedules: a "start" on day X and a "stop" on day X+1.

### Cited Findings
**Syntax**
- Cron has six required fields: `cron(minutes hours day-of-month month day-of-week year)`. Day-of-week takes 1-7 or SUN-SAT. You can't use `*` in both day-of-month and day-of-week; one of them must be `?`. Wildcards are `, - * / ? L W #`. — [AWS Scheduler User Guide: Schedule types](https://docs.aws.amazon.com/scheduler/latest/UserGuide/schedule-types.html)
- Rate syntax is `rate(value unit)`, where unit is minutes, hours, or days. One-time syntax is `at(yyyy-mm-ddThh:mm:ss)`. — [Schedule types](https://docs.aws.amazon.com/scheduler/latest/UserGuide/schedule-types.html)
- All schedule types fire with 60-second precision: a 1:00 schedule invokes between 1:00:00 and 1:00:59. — [Schedule types](https://docs.aws.amazon.com/scheduler/latest/UserGuide/schedule-types.html)

**Timezone and DST**
- Scheduler uses the IANA tz database. You set the zone with `--schedule-expression-timezone "America/New_York"`, and the docs include an `America/New_York` example. — [Schedule types](https://docs.aws.amazon.com/scheduler/latest/UserGuide/schedule-types.html)
- On DST behavior, the docs say: "When time shifts forward in the Spring, if a cron expression falls on a non-existent date and time, your schedule invocation is skipped. When time shifts backwards in the Fall, your schedule runs only once and does not repeat its invocation." The fall example: when 2:30 occurs twice, Scheduler "skips the first 2:30 a.m., before the shift, and runs the schedule only once, at the second 2:30 a.m." — [Schedule types](https://docs.aws.amazon.com/scheduler/latest/UserGuide/schedule-types.html)
- `rate(1 days)` means a 24-hour duration, not a calendar day, so rate schedules drift by an hour across DST. — [Schedule types](https://docs.aws.amazon.com/scheduler/latest/UserGuide/schedule-types.html)

**Universal targets**
- The universal target ARN format is `arn:aws:scheduler:::aws-sdk:{service}:{apiAction}`. `Input` is JSON with the API's request parameters, and `RoleArn` is an execution role that must have permission to call that API. Read-only prefixes (get, describe, list, and others) aren't supported. — [Using universal targets](https://docs.aws.amazon.com/scheduler/latest/UserGuide/managing-targets-universal.html)
- The service segment must be the AWS SDK service identifier, which can differ from the endpoint prefix. — [Using universal targets](https://docs.aws.amazon.com/scheduler/latest/UserGuide/managing-targets-universal.html)
- The CDK docs say universal targets cover "more than 6,000 API operations across over 270 AWS services." — [CDK aws_scheduler README](https://docs.aws.amazon.com/cdk/api/v2/docs/aws-cdk-lib.aws_scheduler-readme.html)
- Changing the ECS UpdateService desired count does not trigger a new deployment. — [ECS UpdateService API (via search summary)](https://docs.aws.amazon.com/AmazonECS/latest/APIReference/API_UpdateService.html)
- If Service Auto Scaling is configured, it can push the desired count back up to its minimum capacity, overriding a manual or scheduled 0. — [AWS Knowledge Center: ECS service auto scaling issues](https://aws.amazon.com/premiumsupport/knowledge-center/ecs-service-auto-scaling-issues/)

**Flexible time windows**
- Mode is `OFF` or `FLEXIBLE` with `MaximumWindowInMinutes`, and you must set one explicitly. A FLEXIBLE window invokes the target at some point within the window after the scheduled time, which spreads out load. — [Flexible time windows](https://docs.aws.amazon.com/scheduler/latest/UserGuide/managing-schedule-flexible-time-windows.html)
- Flexible windows are disabled by default in CDK (`timeWindow: TimeWindow.flexible(Duration...)`). — [CDK aws_scheduler README](https://docs.aws.amazon.com/cdk/api/v2/docs/aws-cdk-lib.aws_scheduler-readme.html)

**Pricing**
- The free tier is 14,000,000 invocations/month across Regions, then $1.00 per million. — [EventBridge pricing](https://aws.amazon.com/eventbridge/pricing/)

**CDK**
- On April 2, 2025, AWS announced GA of the CDK L2 construct library for EventBridge Scheduler, with a backwards-compatibility guarantee across minor versions. — [AWS What's New, Apr 2025](https://aws.amazon.com/about-aws/whats-new/2025/04/aws-cdk-construct-library-eventbridge-scheduler); [AWS DevOps Blog GA post](https://aws.amazon.com/blogs/devops/announcing-the-general-availability-of-the-amazon-eventbridge-scheduler-l2-construct)
- The modules are `aws-cdk-lib/aws-scheduler` (`Schedule`, `ScheduleGroup`, `ScheduleExpression`, `TimeWindow`) and `aws-cdk-lib/aws-scheduler-targets` (`LambdaInvoke`, `EcsRunFargateTask`/`EcsRunEc2Task`, `Universal`, and others). The older `@aws-cdk/aws-scheduler-alpha` package is superseded. — [CDK aws_scheduler_targets README](https://docs.aws.amazon.com/cdk/api/v2/docs/aws-cdk-lib.aws_scheduler_targets-readme.html); [CDK aws_scheduler README](https://docs.aws.amazon.com/cdk/api/v2/docs/aws-cdk-lib.aws_scheduler-readme.html)
- The CDK timezone syntax is `ScheduleExpression.cron({ minute: '0', hour: '23', ..., timeZone: TimeZone.AMERICA_NEW_YORK })`. — [CDK aws_scheduler README](https://docs.aws.amazon.com/cdk/api/v2/docs/aws-cdk-lib.aws_scheduler-readme.html)
- CDK `Universal` target example: `new targets.Universal({ service: 'rds', action: 'stopDBCluster', input: ScheduleTargetInput.fromObject({...}) })`. `service` must be lowercase and `action` camelCase. The auto-generated IAM policy uses `Resource: *`, and the docs recommend scoping it down through `policyStatements`. — [CDK aws_scheduler_targets README](https://docs.aws.amazon.com/cdk/api/v2/docs/aws-cdk-lib.aws_scheduler_targets-readme.html)
- Schedules support `enabled: false`, `start`/`end` dates, schedule groups, retry policy, and a DLQ. `Schedule.metricAllErrors()` and `scheduleGroup.metricTargetErrors()` are available for alarms. — [CDK aws_scheduler README](https://docs.aws.amazon.com/cdk/api/v2/docs/aws-cdk-lib.aws_scheduler-readme.html)

**Limits**
- Default quotas: 10,000,000 schedules per Region, 500 schedule groups, 1,000 invocations/s in us-east-1, and a 256 KB `Input` payload. Completed one-time schedules still count toward the quota unless `ActionAfterCompletion` deletes them. — [Scheduler quotas](https://docs.aws.amazon.com/scheduler/latest/UserGuide/scheduler-quotas.html)

### Inferences
- **Start/stop target (ECS service):** Universal target `arn:aws:scheduler:::aws-sdk:ecs:updateService` with Input `{"Cluster":"mc","Service":"mc","DesiredCount":1}` (0 to stop). In CDK, that is `new targets.Universal({ service: 'ecs', action: 'updateService', input: ScheduleTargetInput.fromObject({ Cluster, Service, DesiredCount: 1 }), policyStatements: [ecs:UpdateService on the service ARN] })`.
- **EC2-backed ECS with an ASG:** If the capacity provider has managed scaling, setting the service count is enough. Without it, a second universal target can call `autoscaling:setDesiredCapacity` with `{"AutoScalingGroupName":..., "DesiredCapacity":1}`. This follows from the universal-target docs; I did not test it.
- **Midnight-crossing window:** Translate "Friday 7pm-1am" into a start of `cron(0 19 ? * FRI *)` and a stop of `cron(0 1 ? * SAT *)`, both in `America/New_York`. A translator should emit start and stop independently and shift the stop's day-of-week forward by one whenever end <= start.
- **DST pitfalls in US Eastern:** Avoid start or stop times between 02:00 and 02:59. A spring-forward stop at 2:30 would be skipped and the server would run until the next stop or auto-stop. A fall-back 1:30 stop runs at the second 1:30, an hour later in elapsed time. Typical gaming hours (afternoon to around midnight) avoid both problems.
- **Flexible windows:** Keep `OFF` for start, because players expect the exact time. A small window on stop is harmless but adds nothing.
- **Precision:** With 60 s precision plus Fargate/EC2 cold start (1-3+ min for a Minecraft JVM, not measured here), the start schedule should fire about 5 minutes before the advertised open time.
- **Safety net:** Each schedule is idempotent (desired count 1 or 0). A missed stop is backstopped by idle auto-stop (section 5).

### Gaps
- I did not confirm the exact universal-target Input casing for ECS (`Cluster`/`Service`/`DesiredCount` follows the API's PascalCase JSON shape). Verify with one test schedule.
- I found no AWS doc that lists ECS updateService explicitly as a tested universal target. It is implied by the "any non-read-only API" rule.

---

## 2. Human-readable schedule format and where it lives (config file vs SSM vs runtime reconciler); pre-open hook

### Takeaway
A YAML map of weekday to time ranges is the simplest format for a non-technical owner, for example `friday: ["19:00-23:00"]` or `weekends: ["14:00-18:00"]`. The CDK app can parse it at synth time into pairs of EventBridge schedules. The simplest and safest place for it is a file in the repo, applied with a redeploy. Keeping it in SSM Parameter Store and reconciling it with a Lambda allows changes without a deploy, but adds a component to maintain. A "pre-open" hook is just a third schedule offset N minutes earlier that targets a backup/update task.

### Cited Findings
- Scheduler has native one-time `at()` schedules with timezone, and `ActionAfterCompletion` can auto-delete them. Both are useful for one-off events such as "Saturday the 14th, 1pm-5pm". — [Schedule types](https://docs.aws.amazon.com/scheduler/latest/UserGuide/schedule-types.html); [Scheduler quotas](https://docs.aws.amazon.com/scheduler/latest/UserGuide/scheduler-quotas.html)
- CDK can create an ECS RunTask schedule directly (`targets.EcsRunFargateTask(cluster, { taskDefinition })`). That is a ready-made way to run a one-shot "backup + update check" task on a schedule. — [CDK aws_scheduler_targets README](https://docs.aws.amazon.com/cdk/api/v2/docs/aws-cdk-lib.aws_scheduler_targets-readme.html)
- Scheduler can also call `lambda:invoke` or `sfn:startExecution` through templated or universal targets, for example a Lambda that snapshots EFS or copies the world to S3. — [Using universal targets](https://docs.aws.amazon.com/scheduler/latest/UserGuide/managing-targets-universal.html)
- Scheduler update calls (`UpdateSchedule`, `CreateSchedule`, `DeleteSchedule`) are available at up to 1,000-5,000 TPS, so a runtime reconciler is easy to build. — [Scheduler quotas](https://docs.aws.amazon.com/scheduler/latest/UserGuide/scheduler-quotas.html)

### Inferences
- **Suggested format (repo file `schedule.yaml`):**
  ```yaml
  timezone: America/New_York
  pre_open_minutes: 15        # backup + update check
  windows:
    friday:   ["19:00-23:30"]
    saturday: ["14:00-18:00", "19:00-01:00"]   # second one crosses midnight
    sunday:   ["14:00-18:00"]
  exceptions:                 # optional one-offs -> at() schedules
    - date: 2026-12-26
      window: "12:00-20:00"
  ```
  Aliases such as `weekends` or `weekdays` can expand at parse time. 24-hour `HH:MM` avoids am/pm ambiguity. Accepting `7pm` too is friendlier, but the parser gets harder.
- **Translation per window:** Create `start` (cron at open minus a lead of about 5 min, DesiredCount 1), `stop` (cron at close, DesiredCount 0, day shifted if it crosses midnight), and an optional `preopen` (cron at open minus `pre_open_minutes`, which runs the backup/update task). Validate at synth time and fail the build on overlapping windows, times in 02:00-02:59, or bad syntax.
- **Option A: config file plus redeploy.** This is the most robust choice: no extra runtime code, the change is visible in git history, and `cdk diff` shows exactly which schedules change. The cost is that a non-technical person can't easily run `cdk deploy`. A GitHub Actions workflow on push to `schedule.yaml` would let them edit the file in the GitHub web UI, but that adds CI setup.
- **Option B: SSM parameter plus reconciler Lambda.** The owner edits the YAML in the Parameter Store console. An EventBridge rule on the SSM "Parameter Store Change" event, or a daily run, triggers a Lambda that diffs and creates or updates schedules in a dedicated schedule group. You get console-only edits, but you also own Lambda code, its IAM (`scheduler:*` on the group plus `iam:PassRole`), and handling for bad input. One YAML typo could silently drop schedules unless the Lambda validates and alerts.
- **Option C: edit the schedules directly** in the EventBridge Scheduler console. That requires reading cron, and CDK drift gets reverted on the next deploy.
- **Recommendation:** Option A, plus the manual controls in section 3 for ad-hoc sessions. That covers most real needs, because schedules change rarely and ad-hoc play is handled by manual start plus idle auto-stop.
- **Pre-open hook:** The simplest robust version may skip a separate schedule altogether. The itzg image pulls the configured version on container start, so "update check" can happen at start, and the backup can run as a sidecar or init step before the server launches. A separate scheduled ECS RunTask N minutes earlier is cleaner if the backup must finish before players arrive and must not hold the world files open. If the server uses EFS, an AWS Backup plan on its own cron is another option.

### Gaps
- I did not research examples of schedule-format conventions from other tools in this session, such as AWS Instance Scheduler "periods" with begin time, end time and weekdays in DynamoDB, or Kubernetes downscaler annotations like `Mon-Fri 07:30-20:30 Europe/Berlin`. These exist and are good precedents, but they are unverified here and uncited.
- I did not verify the exact SSM Parameter Store change-event pattern in this session.

---

## 3. Manual start/stop options for a non-technical operator

### Takeaway
The simplest safe option is a tightly scoped IAM user/role whose only permission is `ecs:UpdateService` (plus `ecs:DescribeServices`) on this one service. The operator gets either a two-line wrapper script (`start-server` / `stop-server`) or a custom SSM Automation runbook with a "count" dropdown, which runs from the console or the AWS Console mobile app without any CLI. A Lambda Function URL with AWS_IAM auth is awkward, because requests must be SigV4-signed and can't simply be clicked in a browser. A Discord bot is the friendliest option but the most work to build and secure.

### Cited Findings
- **ECS console path:** Cluster, then Services, select the service, Update, then set the desired count. — [ECS console docs (via search summary)](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/update-service-console-v2.html)
- **CLI:** `aws ecs update-service --cluster $CLUSTER --service $SERVICE --desired-count 0`. This exact command is what the minecraft-ondemand watchdog uses to shut down. — [minecraft-ondemand watchdog.sh](https://raw.githubusercontent.com/doctorray117/minecraft-ondemand/main/minecraft-ecsfargate-watchdog/watchdog.sh)
- **SSM Automation:** The `aws:executeAwsApi` action calls almost any AWS API by boto3 Service/Api name with parameters, with a 25-second max per action. A custom runbook can therefore call `ecs` `UpdateService`. — [SSM aws:executeAwsApi](https://docs.aws.amazon.com/systems-manager/latest/userguide/automation-action-executeAwsApi.html)
- I found no AWS-managed runbook that sets an ECS service desired count. `AWS-ECSRunTask` runs a standalone task, and `AWS-UpdateAmazonECSAgent` updates the agent, so a custom document is needed. — [AWS-ECSRunTask](https://docs.aws.amazon.com/systems-manager-automation-runbooks/latest/userguide/aws-run-ecs-task.html); [AWS-UpdateAmazonECSAgent](https://docs.aws.amazon.com/systems-manager-automation-runbooks/latest/userguide/automation-aws-update-ecs-agent.html)
- **Lambda Function URL, AWS_IAM:** Callers need `lambda:InvokeFunctionUrl` and, for new function URLs since October 2025, also `lambda:InvokeFunction`. Requests are authenticated with IAM. — [Lambda function URL auth](https://docs.aws.amazon.com/lambda/latest/dg/urls-auth.html)
- **Lambda Function URL, NONE:** "Any unauthenticated user with your function URL can invoke your function." AWS recommends the `lambda:InvokedViaFunctionUrl` condition. — [Lambda function URL auth](https://docs.aws.amazon.com/lambda/latest/dg/urls-auth.html)
- **minecraft-ondemand's DNS-triggered start:** A Route 53 query log feeds a Lambda that sets desired count 1. The README notes that any DNS lookup can start the server, including friends' clients refreshing server lists, and that the ECS policy is broader (`ecs:*`) than needed. — [minecraft-ondemand README](https://github.com/doctorray117/minecraft-ondemand)
- **Auto scaling interaction:** Service Auto Scaling min capacity can override a manual 0. — [AWS Knowledge Center](https://aws.amazon.com/premiumsupport/knowledge-center/ecs-service-auto-scaling-issues/)

### Inferences (comparison)
| Option | Operator effort | Build effort | Security considerations |
|---|---|---|---|
| ECS console "Update service" | Many clicks, easy to mis-set other fields (task def, deployment config) | None | The operator needs ECS console read/update rights; broad console access risks accidental changes. Scope with IAM to one service ARN. |
| Raw CLI one-liner | Must install CLI, configure credentials, and type cluster/service names | None | Long-lived access keys on a laptop. Prefer `aws login`/SSO or short-lived credentials; scope IAM to `ecs:UpdateService` on one ARN. |
| Wrapper scripts (`start.sh`, `stop.sh`, `status.sh`) | Double-click or type one word; the script can also wait for RUNNING and print the IP | Trivial | Same credential concerns as the CLI. Hard-code the cluster and service so typos are impossible, and print a clear success/failure message. |
| Custom SSM Automation runbook (`MC-SetServer`, parameter `Action: start/stop` → executeAwsApi `ecs:UpdateService`) | In the console: Systems Manager, Automation, Execute, pick a value, Run. Works in a phone browser or the mobile app | Small (one YAML doc in CDK via `CfnDocument`) | The operator gets `ssm:StartAutomationExecution` on that one document. The runbook assumes a role with only `ecs:UpdateService`. Auditable in Automation history and CloudTrail. Good least-privilege story. |
| Lambda Function URL (AWS_IAM) | Not usable from a browser, because requests must be SigV4-signed (a CLI script or `awscurl` is needed) | Small | Strong auth but no UX advantage over the CLI. With NONE auth, anyone with the URL can start the server (cost risk); adding a secret-in-URL token is security-by-obscurity. |
| Discord bot (`/start`, `/stop`, `/status`) | Best UX: friends can start it themselves | Medium to high: an interactions endpoint (Lambda + Function URL with Discord Ed25519 signature verification) plus role checks | The bot token is a secret to manage (Secrets Manager). Restrict commands to a Discord role. Rate-limit starts. Auto-stop is the cost backstop. |
| AWS Console mobile app | Can view ECS and run some actions; not verified that it supports ECS update-service or SSM Automation execution | None | Same IAM scoping. Phone MFA is convenient. |

- **Recommended:** An IAM role scoped to the single service (`ecs:UpdateService`, `ecs:DescribeServices`, plus `ecs:ListTasks`/`DescribeTasks` and `ec2:DescribeNetworkInterfaces` to show the IP), MFA on the login, and two ways in: (a) the SSM runbook for console users, and (b) `start`/`stop`/`status` wrapper scripts for CLI users. A Discord bot is a phase-2 nice-to-have.
- A "status" action matters as much as start/stop, because non-technical users need to know whether the server is up and what address to use. If the task gets a new public IP each start, a stable DNS name updated by the task (as minecraft-ondemand does) or an Elastic IP on EC2 is needed.

### Gaps
- I did not verify which actions the AWS Console Mobile App supports for ECS services or SSM Automation as of 2025-2026.
- I did not research Discord interaction-endpoint implementation details or existing Discord-to-ECS bot projects.

---

## 4. Auto-stop when idle (cost safety net)

### Takeaway
There are two proven patterns. (a) itzg `ENABLE_AUTOSTOP=TRUE` makes the server process exit after a configurable idle time (defaults: 30 min if nobody joins after start, 60 min after the last player leaves). On ECS, a container exit alone will be restarted by the service unless desired count is also set to 0. (b) minecraft-ondemand runs a watchdog sidecar that counts ESTABLISHED TCP connections on 25565 and calls `aws ecs update-service --desired-count 0` after `SHUTDOWNMIN` (default 20) idle minutes. Pattern (b), or (a) plus a hook that zeroes the service, is what an ECS service needs.

### Cited Findings
- itzg variables: `ENABLE_AUTOSTOP=TRUE`, `AUTOSTOP_TIMEOUT_EST` (default 3600 s after the last disconnect), `AUTOSTOP_TIMEOUT_INIT` (default 1800 s after start with no joins), `AUTOSTOP_PERIOD` (default 10 s). A `/data/.skip-stop` file suppresses stopping. It is incompatible with autopause, the restart policy must be "no", and the docs describe the feature as niche, for example "reducing billing on AWS Fargate". `USES_PROXY_PROTOCOL` is needed behind a proxy. — [docker-minecraft-server Autostop docs](https://docker-minecraft-server.readthedocs.io/en/latest/misc/autopause-autostop/autostop/)
- The minecraft-ondemand watchdog counts connections with `netstat -atn | grep :25565 | grep ESTABLISHED | wc -l`. It calls `zero_service` (`aws ecs update-service ... --desired-count 0`) on SIGTERM, when no server is detected within 10 min, when no connection arrives within `STARTUPMIN` (default 10), and after `SHUTDOWNMIN` (default 20) idle minutes. It also handles Spot interruption and sends optional SNS/Twilio notifications. — [watchdog.sh](https://raw.githubusercontent.com/doctorray117/minecraft-ondemand/main/minecraft-ecsfargate-watchdog/watchdog.sh); [minecraft-ondemand README](https://github.com/doctorray117/minecraft-ondemand)
- The README estimates about $1.50/month for 20 hours of play on Fargate Spot (about $0.0149/h) plus $0.50 for the Route 53 zone. — [minecraft-ondemand README](https://github.com/doctorray117/minecraft-ondemand)

### Inferences
- In an ECS service, if itzg autostop makes the essential container exit, ECS sees the task stop below desired count 1 and launches a replacement. Autostop alone therefore causes a restart loop or an endless cycle of idle restarts. Fixes: (1) a sidecar watchdog that sets desired count to 0, (2) an EventBridge rule on the ECS "Task State Change" STOPPED event with a stop code from essential-container exit, feeding a tiny Lambda (or universal-target-like action) that sets desired count to 0, or (3) the task role calling UpdateService itself from a shutdown hook. Option (1) is battle-tested in minecraft-ondemand.
- A TCP-connection count can be fooled by scanners or status pings holding brief connections. Short-lived pings rarely line up with a 1-minute poll for long enough, but a persistent bot could keep the server alive. Querying player count through RCON `list` or the status protocol (as itzg does) is more accurate.
- Recommended values for friends: a 15-30 min initial timeout and 15-20 min after the last player leaves. Combined with the scheduled stop, this caps the cost of a forgotten manual start.
- Add a CloudWatch alarm on the ECS service `RunningTaskCount` above 0 for more than X hours (for example 8), or an AWS Budget, as a final safety net.

### Gaps
- I did not find an official itzg doc describing the exact ECS behavior when the autostop process exits (container exit code, interaction with service restarts). The restart-loop behavior is an inference from how ECS services work.

---

## 5. IP allow-listing: limits, dynamic IPs, "learn the IP" approaches

### Takeaway
The AWS limits are a non-issue for 6-8 friends: 60 inbound rules per security group by default, counted separately for IPv4 and IPv6. The real cost is maintenance, because residential IPs change, CGNAT and mobile connections share or rotate addresses, and every change locks a friend out until someone updates the rule. Learning the IP on first connect is impossible when the security group blocks first, so a self-service "register my IP" link is the only learn-style approach a non-technical group could actually run. For this threat model it is optional, not required (see section 6).

### Cited Findings
- **Security groups:** The default is 60 inbound and 60 outbound rules per SG (adjustable), enforced separately for IPv4 and IPv6. The default is 5 SGs per ENI (adjustable up to 16), and rules × SGs per ENI cannot exceed 1,000. — [VPC quotas](https://docs.aws.amazon.com/vpc/latest/userguide/amazon-vpc-limits.html)
- **NACLs:** 20 rules per NACL, separately inbound and outbound, adjustable to at most 40 each, with a possible network performance impact. — [VPC quotas](https://docs.aws.amazon.com/vpc/latest/userguide/amazon-vpc-limits.html)
- **Customer-managed prefix lists:** 100 per Region, up to 1,000 entries each. A reference counts as the list's *max entries* against the SG rule quota, so a prefix list with max 20 counts as 20 rules. Increases go through a support case. — [VPC quotas](https://docs.aws.amazon.com/vpc/latest/userguide/amazon-vpc-limits.html)
- **Dynamic residential IPs:** A DigitalOcean community user with friends on dynamic IPs found allow rules break when addresses change. Commenters note admins must edit the allowlist every time, and the poster reported the name-based whitelist alone kept strangers out. — [DigitalOcean community Q&A](https://www.digitalocean.com/community/questions/how-to-set-up-a-firewall-with-exceptions-for-dynamic-ips-for-a-minecraft-server); [Lemmy discussion](https://next.lemm.ee/comment/14656200)
- **Server logs:** Minecraft records client IPs in console/log on join by default (`log-ips=true`). — [Minecraft Wiki server.properties](https://minecraft.wiki/w/Server.properties)
- **IP-allow plugins:** Plugins and mods exist for IP-based allow control inside the server, for example IPWL, which pins players to IPs and supports temporary access. These run after the TCP connection is accepted, so they don't stop scanners from discovering the port. — [IPWL on Modrinth](https://modrinth.com/mod/ipwl)
- **minecraft-ondemand** leaves ports open to "Anywhere" and calls source-IP restriction out of scope. — [minecraft-ondemand README](https://github.com/doctorray117/minecraft-ondemand)

### Inferences (approach assessment)
- **Static SG rules per friend (/32):** Easy at first, then a recurring chore. Every IP change means a friend can't connect until someone updates the rule. For a non-technical operator this becomes support tickets. Rules for whole ISP ranges (/16-/20) are more stable but let in much of the ISP's customer base, which defeats most of the point.
- **CGNAT:** A friend behind carrier-grade NAT, which is common on mobile, Starlink and some fixed-wireless or fiber ISPs, shares a public IPv4 with many strangers. Allow-listing it admits them all, and the address may rotate. Phone hotspots are the worst case.
- **IPv6:** Many residential ISPs hand out IPv6 prefixes that change too, and privacy addresses rotate the host part. Allow-listing a /56 or /64 prefix is more stable than a single address. This only helps if the task has IPv6 (a dual-stack VPC/subnet; Fargate supports IPv6 in dual-stack, not verified here) and the client prefers v6. IPv6 SG rules count separately (60 more).
- **Learn on first connect from the log:** Circular. If the SG blocks, there is no connection and no log line. It only works with an "open window" variant: open 25565 to 0.0.0.0/0 for a short period (for example the first 10 minutes of a session, or on demand), parse `logged in with entity id ... from /x.x.x.x` for whitelisted names, add those IPs to the SG or prefix list, then close it. This is feasible with a sidecar plus `ec2:AuthorizeSecurityGroupIngress`, but it re-exposes the port to scanners every session and adds moving parts. Medium maintenance.
- **VPC Flow Logs:** Show source IPs of rejected connection attempts but carry no player identity. You could match "a friend says they can't connect" to a REJECT from their IP, but that is a human workflow, not automation. Low value here.
- **Self-service "register my IP" link:** The most practical learn-style option. A Lambda Function URL (or API Gateway) that, given a valid per-friend secret token (for example `https://.../register?k=<token>`), reads the caller's source IP and upserts it into a managed prefix list (max entries about 16, one slot per friend, replacing that friend's old entry). The friend clicks the link from the PC they play on whenever they can't connect. Security: the token is the only gate, so treat the link like a password and rotate on leak. Rate-limit. The Lambda's IAM is scoped to `ec2:ModifyManagedPrefixList` on one list. This is real code to build and own. Note that the link must be opened from the same network/IP the game client uses (VPNs and IPv4/IPv6 mismatches cause confusion).
- **Port knocking:** Not practical for non-technical friends on Windows/consoles, and SGs can't implement knock sequences natively. Not recommended.
- **itzg log parser:** No built-in itzg feature for this was found. It would be a custom sidecar, the same as the open-window approach.
- **Overall:** For 6-8 friends, IP allow-listing is optional hardening with ongoing friction. If done, the register-my-IP link plus prefix list is the only option with tolerable UX. Otherwise rely on whitelist plus online-mode plus scheduled uptime (section 6).

### Gaps
- I did not verify Fargate IPv6 / dual-stack task support specifics or SG behavior for IPv6 in this session.
- I found no published experience reports of "register my IP" endpoints for Minecraft specifically. The design above is an inference.

---

## 6. Real DDoS and abuse risk for a small private server; is allow-listing worth it?

### Takeaway
Internet-wide scanners will find any server open on 25565, usually within hours to days, and some scanning groups exist specifically to grief. A server with **online-mode=true and a whitelist (enforced)** already blocks joins by strangers, which is the realistic threat (griefing). Volumetric DDoS against an unknown friends server is uncommon. Shield Standard gives free, automatic L3/L4 mitigation, but **no cost protection** (that is Shield Advanced at about $3,000/month). Data transfer out above the free 100 GB/month is billed, although inbound floods are not charged as egress. For 6-8 friends, whitelist + online-mode + scheduled uptime + `hide-online-players` is usually enough. IP allow-listing is optional extra hardening.

### Cited Findings
- **Scanning and griefing ecosystem:**
  - A first-hand account by a scanner author describes masscan-based scanning of all IPv4 for Minecraft servers, honeypot joins from Copenheimer users (including its lead developer), Shodan pings, and griefers. It also describes a bot that joined offline-mode servers and tried past usernames until it found an admin. — [matdoes.dev: minecraft scanning](https://matdoes.dev/minecraft-scanning)
  - The matscan FAQ says "several griefing/harassment groups use their own server scanners", so you should secure the server even though matscan's data is private. Its advice for a private server is to turn on the whitelist, keep online-mode on (or use an auth plugin), keep backups, and firewall exposed BungeeCord backends. — [matscan FAQ](https://matdoes.dev/matscan.md)
  - OpenHeimer describes itself as an open-source copy of Copenheimer for scanning the internet for exposed servers, created May 2022. Other 2022 masscan-based scanners carry "grief" tags. — [ecosyste.ms OpenHeimer](https://awesome.ecosyste.ms/projects/github.com%2Ferrornointernet%2Fopenheimer)
  - ServerSeeker is described as mass-scanning open servers and logging which servers players visit. There are anti-scan mods that show default server info to unknown clients. — [Modrinth ServerSeeker-related page](https://modrinth.com/project/pdIAXZgn); [Modrinth antiscan](https://modrinth.com/project/antiscan)
  - A hosting-vendor page claims botnets continuously sweep IPv4 for Minecraft servers. This is a vendor claim. — [KittyScan protect](https://kittyscan.com/protect)
- **What server.properties already protects:**
  - `online-mode` (default true) means only accounts verified against Mojang/Microsoft can join. `white-list` restricts joins to listed players (the wiki notes the default became true in 26.3 snapshot 2). `enforce-whitelist` kicks online players who are removed from the list. — [Minecraft Wiki server.properties](https://minecraft.wiki/w/Server.properties)
  - `hide-online-players` (default false) stops sending the player list in status responses. `enable-status=false` makes the server appear offline in server lists while it still accepts connections. — [Minecraft Wiki server.properties](https://minecraft.wiki/w/Server.properties)
- **Shield Standard** is automatic and free for all customers. It defends against the most common network and transport layer DDoS attacks, with particular benefit for Route 53, CloudFront and Global Accelerator, which get "comprehensive availability protection against all known network and transport layer attacks". — [AWS Shield Standard overview](https://docs.aws.amazon.com/waf/latest/developerguide/ddos-standard-summary.html)
- **DDoS cost protection** (service credits for scaling and data-transfer spikes from DDoS on protected EC2, ELB, CloudFront, Global Accelerator and Route 53) is a Shield Advanced feature. Advanced needs a 1-year commitment at about $3,000/month plus DTO fees. — [AWS Shield pricing](https://aws.amazon.com/shield/pricing); [Shield FAQs](https://aws.amazon.com/shield/faqs); [Shield Advanced service credit docs](https://docs.aws.amazon.com/waf/latest/developerguide/ddos-request-service-credit.html)
- **Data transfer:** 100 GB/month of data transfer out to the internet is free, aggregated across services and Regions. All in-use and idle Elastic IPs and public IPv4 addresses are charged (rates are on the VPC pricing page). — [EC2 on-demand pricing](https://aws.amazon.com/ec2/pricing/on-demand/)

### Inferences
- **Realistic threat ranking for 6-8 friends:**
  1. Strangers joining and griefing: blocked by online-mode + whitelist.
  2. Credential or OP abuse from exposed RCON: don't expose RCON (25575) in the SG. The scanning author found "a few hundred" servers with the default itzg RCON password "minecraft" exposed ([matdoes.dev](https://matdoes.dev/minecraft-scanning)). This is a more important control than IP allow-listing.
  3. Plugin, mod or log4shell-class exploits: keep the server updated, which the pre-open update check helps with.
  4. Small L4 floods: handled by Shield Standard.
  5. Large targeted DDoS: rare for an obscure friends server, more likely if someone in the group annoys a griefer.
- **Cost exposure from abuse:** Inbound traffic to EC2/Fargate is free, so SYN floods mostly cost nothing directly. Egress grows only if the server responds (status pings return small payloads). A server that runs only during scheduled windows, with idle auto-stop, has a small exposure window. No published incident of a small Minecraft server's AWS egress bill spiking from abuse was found. Treat this as low risk, and add an AWS Budget alert on data transfer as the backstop.
- **Non-default port:** This reduces exposure to scanners that only probe 25565. The scanning author did modify masscan to scan all ports, so it is obscurity, not security. It costs friends one extra `:port` in the address, or nothing with an SRV record.
- **Is allow-listing worth it?** For this group, usually not as the primary control. Recommended baseline: online-mode=true, whitelist on plus enforce-whitelist, RCON not exposed (or a strong random password and no SG rule), `hide-online-players=true`, optionally a non-default port with an SRV record, scheduled uptime plus idle auto-stop, backups before each session, and an AWS Budget. Allow-listing is optional hardening if the operator accepts the register-my-IP workflow (section 5).
- **ECS public IP:** Each new Fargate task with a public IP gets a different IP unless fronted by an NLB or EIP (Fargate tasks can't take an EIP directly; not verified here). Rotating IPs also make the server harder for scanners to keep tracking between sessions, a minor side benefit.

### Gaps
- I found no authoritative news coverage (for example a mainstream outlet) of the 2022 Copenheimer griefing wave in this session. The details come from first-hand blog posts and project pages.
- I found no quantified data on how fast a new 25565 server is discovered or on what share of scanners probe non-default ports.
- I did not retrieve the exact us-east-1 DTO per-GB rate ($0.09/GB first 10 TB is widely cited but not verified here) or the public IPv4 hourly rate ($0.005/h, also unverified this session).
- I found no reliable Reddit or admin-forum stats on DDoS frequency against small private servers.
