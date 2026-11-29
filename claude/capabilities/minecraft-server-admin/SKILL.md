---
name: minecraft-server-admin
description: Owner-level changes to the AWS Minecraft server infrastructure. Change the server size (small/medium/large), MOTD, difficulty or alert email in src/CDK/config/server.yaml and deploy with `mc deploy`; check costs and dashboards. Use when the user says the server lags, wants a bigger/smaller server, or wants to redeploy.
---

# Minecraft server: size, settings and deploy

Deploying changes real AWS infrastructure and needs administrator credentials. **Always confirm with the user before deploying.** Never deploy while the server is running.

## Sizes (`size` in `src/CDK/config/server.yaml`; all ARM Graviton)

| size | instance | RAM / heap | about $/hour while on | good for |
|---|---|---|---|---|
| small | m8g.medium | 4 GiB / 2G | 0.045 | 1–4 players |
| medium (default) | m8g.large | 8 GiB / 4G | 0.090 | 6–10 players |
| large | m8g.xlarge | 16 GiB / 10G | 0.180 | 10–20 players, big builds |

The fixed cost (Elastic IP, ~$3.65/mo) doesn't depend on size. Lag alarms or "TickTimeMs" above 50 ms on the Health dashboard suggest going up one size.

`viewDistance` (3-32, Minecraft's default 10) is how far players can see; 32 roughly needs `large`. `simulationDistance` (5-32) is where crops grow and mobs move and costs the most CPU; keep it near 10.

## Workflow
1. Edit `src/CDK/config/server.yaml` (`size`, `motd`, `difficulty`, `maxPlayers`, `viewDistance`, `simulationDistance`, `alerts.email`, `alerts.monthlyBudgetUsd`). Players and the schedule are **not** changed here after the first deploy; use the minecraft-players / minecraft-schedule skills.
2. Validate locally: `cd src/CDK && npx tsc && npm test`. Optionally `npx cdk diff` and summarize the diff for the user.
3. Confirm with the user. Then `scripts/mc stop` (if running) and `scripts/mc deploy`. Docker/Colima must be running (`colima start`). The deploy takes several minutes and may ask to approve IAM changes; let the user approve.
4. Afterwards: `mc start` if they want to play, and report the result.

## Costs and health
- Dashboards: CloudWatch → `Minecraft-<server>-Health` and `-Costs` (URLs in the stack outputs `HealthDashboardUrl` / `CostsDashboardUrl`).
- Budget: `minecraft-<server>-monthly`, account-wide, emails at 80% actual and 100% forecast.
- Expected cost is about $6/month at ~20 server-hours.
