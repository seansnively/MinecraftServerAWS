# Architecture Decisions

Source of analysis: `research.md`. Decision numbers match its "Key decisions to confirm" table.

| # | Decision | Choice | Status | Date |
|---|---|---|---|---|
| 1 | Platform | ECS on EC2 + one retained Elastic IP (~$6/mo) | ✅ Confirmed by user | 2026-11-21 |
| 4 | Instance architecture | ARM / Graviton. Default `m8g.large` (2 vCPU / 8 GiB) | ✅ Confirmed by user | 2026-11-21 |
| 5 | Auto-update policy | Apply automatically: latest *release* ~20 min before each scheduled open, after a `pre-update/` backup. Never snapshots. Never versions needing Java > 25. Restores refuse downgrade unless forced. | ✅ Confirmed by user | 2026-11-21 |
| 7 | Idle auto-stop | **None.** The server only stops by schedule or by manual stop. Keep the long-running-task alarm and AWS Budget as cost backstops (alerts only, not a stop). | ✅ Confirmed by user | 2026-11-21 |
| 8 | Backup history | `auto/`: keep the last 4 (15-min interval). `shutdown/` and `pre-update/`: keep **60 days**, via S3 lifecycle expiration. | ✅ Confirmed by user | 2026-11-21 |
| 2 | EC2 shape | ASG min 0 / max 1. Instance terminated on stop; world lives in S3. | ✅ Delegated to Claude | 2026-11-21 |
| 3 | Scale mechanism | ECS capacity provider with managed scaling and managed termination protection. One knob: service desiredCount. | ✅ Delegated to Claude | 2026-11-21 |
| 6 | Schedule editing | **No redeploy.** `schedule.yaml` lives in an SSM parameter. A reconciler Lambda validates it and syncs the EventBridge Scheduler group. | ✅ Confirmed by user | 2026-11-21 |
| 9 | IP allow list | **On by default** (user, 2026-11-23; was off). Managed prefix list that ships empty; 0.0.0.0/0 in it means off. Edited with `mc ips`, no redeploy. The original `ipAllowList` prop did nothing and was removed. | ✅ Confirmed by user | 2026-11-23 |
| 10 | Whitelist identity | Operator gives usernames. A tool resolves them to UUIDs, which are stored in SSM. SYNCHRONIZE mode, enforce on, online mode on. | ✅ Confirmed by user | 2026-11-21 |
| 11 | Spot | **No Spot.** On-demand only (user: "needs dedicated compute"). Default (shared) tenancy, not paid Dedicated Instances. No Spot prop exposed. | ✅ Confirmed by user | 2026-11-21 |
| 12 | Dashboards | Two CloudWatch dashboards: **Service Health** and **Costs** (details in TASKS 3.18/3.19) | ✅ Requested by user | 2026-11-21 |
| 13 | Container builds | Docker via Colima (local). CDK `DockerImageAsset` for the Java image and an ECR mirror of the pinned itzg image (linux/arm64) | ✅ Confirmed by user | 2026-11-21 |
| 14 | Lambda language | Java 25 (same Gradle build as the sidecar) | ✅ Confirmed by user | 2026-11-21 |
| 15 | Operator scripts | Both bash (`mc`) and PowerShell (`mc.ps1`), feature-identical | ✅ Confirmed by user | 2026-11-21 |
| 16 | Manual on/off | `mc start/stop/status`, SSM console runbooks, and Claude capabilities, all setting the service desiredCount. The schedule only acts at its own times. | ✅ Confirmed | 2026-11-21 |
| 17 | Stack layout | Single stack; stateful resources (S3, EIP, SSM params, secret) are RETAIN | ✅ Claude's call | 2026-11-21 |
| 18 | Multiple worlds | Several worlds per server, one active. World id `<name>-<createdVersion>`; per-world S3 prefix, WORLD.json, retention, version hold. `mc world list/new/load/save/delete`. | ✅ Requested by user | 2026-11-21 |
| 19 | EIP attach | User data on the instance associates the EIP before the ECS agent starts. **Replaces** the lifecycle-hook Lambda, so there's no `EipAttacher` Lambda. | ✅ Claude's call | 2026-11-21 |
| 20 | Final snapshot ordering | `backup` (dependent) stops first and takes the final snapshot over RCON (kick, save-off, flush) while `minecraft` is still up | ✅ Claude's call | 2026-11-21 |
| 21 | Java image build | Multi-stage Dockerfile runs the Gradle wrapper inside Docker, so `cdk deploy` builds everything with no separate Gradle step | ✅ Claude's call | 2026-11-21 |
| 22 | Schedule mechanics | The reconciler expands the YAML into concrete one-time `at()` schedules for a rolling 21-day horizon, re-planned nightly, on every edit, and on deploy. This replaces recurring cron rules: skips, one-offs, midnight windows and DST become date arithmetic. | ✅ Claude's call | 2026-11-21 |
| 23 | Monitoring scope | Billing metrics (SEARCH per service) + AWS Budget instead of a Cost Explorer widget Lambda; account-wide budget ($15) until the cost-allocation tag is activated | ✅ Claude's call | 2026-11-21 |
| 24 | World options and saves | `mc world new --creative/--seed`, `mc world select`; mode and seed live in WORLD.json and restore writes them to server.properties. An explicitly chosen older save runs on its own version, so upgrades can be undone. | ✅ Requested by user | 2026-11-23 |
| 25 | Minecraft EULA | Accepted by the owner; the server sets `EULA=TRUE` | ✅ Confirmed by user | 2026-11-23 |
| 26 | Schedule | None for now (`weekly: {}`); manual start/stop. Auto-updates therefore only run via `mc start --update`. | ✅ Confirmed by user | 2026-11-23 |

## Notes
- **Cost dashboard data sources.**
  - CloudWatch `AWS/Billing EstimatedCharges` lives only in us-east-1, which is our region. It requires enabling "Receive CloudWatch billing alerts" in Billing preferences (a one-time manual step) and updates ~every 6 hours.
  - For per-service and daily detail, add a custom widget Lambda calling Cost Explorer. That costs $0.01 per API request, so cache the result.
  - Optional: a cost-allocation tag on all resources.

- **Docker runtime.** Start it with `colima start` after a reboot, or `brew services start colima` to auto-start at login (not enabled).
