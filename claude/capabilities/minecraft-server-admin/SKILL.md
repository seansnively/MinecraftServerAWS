---
name: minecraft-server-admin
description: Owner-level changes to the AWS Minecraft server infrastructure. Change the server size (small/medium/large), render/view distance, simulation distance, max players, MOTD, difficulty or alert email in src/CDK/config/server.yaml and deploy with `mc deploy`; check costs, billing and dashboards. Use when the user says the server lags, wants a bigger/smaller server, a longer render distance, or wants to redeploy.
---

# Minecraft server: size, settings and deploy

Deploying changes real AWS infrastructure and needs administrator credentials. **Always confirm with the user before deploying.** Never deploy while the server is running.

## Sizes (`size` in `src/CDK/config/server.yaml`; all ARM Graviton)

| size | instance | RAM / heap | about $/hour while on | good for |
|---|---|---|---|---|
| small | m8g.medium | 4 GiB / 2G | 0.045 | 1–4 players |
| medium (schema default) | m8g.large | 8 GiB / 4G | 0.090 | 6–10 players |
| large | m8g.xlarge | 16 GiB / 10G | 0.180 | 10–20 players, big builds |

Read the current values from `src/CDK/config/server.yaml` rather than assuming (as of 2026-11-29: `size: large`, `viewDistance: 32`, `simulationDistance: 10`, `maxPlayers: 10`).

The fixed cost (Elastic IP, ~$3.65/mo) doesn't depend on size. Lag alarms or "TickTimeMs" above 50 ms on the Health dashboard suggest going up one size.

`viewDistance` (3-32, Minecraft's default 10) is how far players can see; 32 roughly needs `large` and suits up to ~6-10 players who stay near each other. If it lags, lower `viewDistance` before buying a bigger size. `simulationDistance` (5-32) is where crops grow and mobs move and costs the most CPU; keep it near 10.

## Workflow
1. Edit `src/CDK/config/server.yaml` (`size`, `motd`, `difficulty`, `maxPlayers`, `viewDistance`, `simulationDistance`, `alerts.email`, `alerts.monthlyBudgetUsd`). Players and the schedule are **not** changed here after the first deploy; use the minecraft-players / minecraft-schedule skills.
2. Validate locally: `cd src/CDK && npx tsc && npm test`. Optionally `npx cdk diff` and summarize the diff for the user.
3. Confirm with the user. Then `scripts/mc stop` (if running) and `scripts/mc deploy`. Docker/Colima must be running (`colima start`). The deploy takes several minutes and may ask to approve IAM changes; let the user approve.
4. Verify: `mc status` shows STOPPED; the service's task definition has the new values (e.g. `VIEW_DISTANCE`, `MEMORY`). Report what changed.
5. Afterwards: `mc start` only if they want to play.

Deploys also apply changes to the operator policy (`minecraft-<server>-operator`), so non-admin operators only get new permissions (e.g. `mc servers` needs `cloudformation:ListStacks`) after a deploy.

Personal details (player names, email) go in the git-ignored `src/CDK/config/server.local.yaml`, never in `server.yaml`. `src/CDK/cdk.context.json` is git-ignored too (it holds the account ID); don't commit it.

## Costs and health
- Dashboards: CloudWatch → `Minecraft-<server>-Health` and `-Costs` (URLs in the stack outputs `HealthDashboardUrl` / `CostsDashboardUrl`).
- Budget: `minecraft-<server>-monthly`, account-wide, emails at 80% actual and 100% forecast.
- Expected cost on `large`: about $0.18/hour while on, plus ~$3.65/month for the IP and a few cents of S3. At ~20 hours/month that's roughly $7-8.
- Month-to-date by service: `aws ce get-cost-and-usage --time-period Start=YYYY-MM-01,End=<tomorrow> --granularity MONTHLY --metrics UnblendedCost --group-by Type=DIMENSION,Key=SERVICE`. Cost data lags 8-24 hours, so a fresh session shows $0.
- One AWS account can hold several servers (`mc servers`), but budgets and billing metrics are account-wide, not per server.
