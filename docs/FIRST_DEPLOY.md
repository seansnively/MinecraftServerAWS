# First deploy

<!-- guides-nav -->
> **Guides:** [Home](../README.md) · [Get the files](GET_THE_FILES.md) · [Getting started (Mac)](GETTING_STARTED.md) · [Windows: Command Prompt](WINDOWS_CMD.md) · [Windows: PowerShell](WINDOWS_POWERSHELL.md) · [Quick answers](QUICK_REFERENCE.md) · [Operator guide](OPERATOR_GUIDE.md) · **First deploy** · [Developer guide](DEVELOPER_GUIDE.md) · [Claude skills](../claude/capabilities/README.md)
<!-- /guides-nav -->

Do this once, on the computer that has this repository (a Mac, for the owner). It takes about 30 minutes, most of it waiting.

## 1. Tools

| Tool | Check | Install (Mac) |
|---|---|---|
| AWS CLI v2 | `aws --version` | `brew install awscli` |
| Node.js 22+ | `node -v` | `brew install node` |
| Docker engine | `docker info` | `brew install colima docker docker-buildx`, then `colima start` |
| Java 25 (optional: faster Lambda builds) | `java -version` | `brew install openjdk@25` |

Docker must be running during `deploy`: it builds the two container images for arm64. After a reboot, run `colima start`.

## 2. Sign in to AWS

```bash
aws login                 # or: aws sso login --profile <yours>
aws sts get-caller-identity   # shows the account you're about to deploy into
```

Deploying needs administrator rights in the account. Everything goes into **us-east-1**.

## 3. Fill in the settings

Edit **`src/CDK/config/server.yaml`**:

```yaml
serverName: friends            # becomes part of every name: stack Minecraft-friends, mc servers lists it
size: medium                   # small | medium | large
motd: "Friday night crew"
difficulty: normal
viewDistance: 10               # how far players can see, 3-32 (32 needs size: large)
simulationDistance: 10         # where crops grow and mobs move, 5-32
players: [Alice, Bob, Carol]   # Minecraft Java usernames who may join
ops: [Alice]                   # admins (must also be in players)
alerts:
  email: you@example.com       # health alerts + budget emails
  monthlyBudgetUsd: 15
```

Keep personal details out of git: put `players`, `ops` and `alerts.email` in **`src/CDK/config/server.local.yaml`** instead. It is ignored by git and overrides `server.yaml`.

Edit **`src/CDK/config/schedule.yaml`**. The format is explained in the [operator guide](OPERATOR_GUIDE.md#the-schedule).

Both files only **seed** the first deploy. After that, players and the schedule are changed with `mc players …` and `mc schedule edit`. Editing these files again does not overwrite those changes. The size, MOTD, difficulty and alert email do come from `server.yaml` on every deploy.

## 4. Deploy

```bash
cd src/CDK
npm ci
npx cdk bootstrap aws://$(aws sts get-caller-identity --query Account --output text)/us-east-1   # once per account
npx cdk deploy
```

The first deploy builds the images, takes 10–15 minutes, and asks you to approve the IAM changes.

When it finishes it prints the outputs. Note **`ServerAddress`**, which is what players type into Minecraft.

## 5. One-time account settings

1. **Confirm the alert email.** AWS sends "AWS Notification - Subscription Confirmation" to the alert address. Click the link, or you won't get alerts. Budget emails go out regardless.
2. **Turn on billing metrics** so the Costs dashboard has data: AWS console, then **Billing and Cost Management**, then **Billing preferences**, then **Alert preferences**, then **Receive CloudWatch billing alerts**, then Save. The first numbers show up within a day.
3. **Give the operator access** (if someone other than you runs the server day to day): attach the managed policy named in the **`OperatorPolicyArn`** output, `minecraft-<server>-operator`, to their IAM user or role. They need the AWS CLI and a sign-in (see the operator guide).

## 6. First start and checks

```bash
cd ../..                      # repository root
scripts/mc setup              # finds the server (or: scripts/mc setup <serverName>)
scripts/mc status
scripts/mc ips add 1.2.3.4 YOURNAME   # IP filtering is on: allow your own address (search: what is my IP)
scripts/mc start              # first start: 3-6 minutes (generates the world)
```

Then go through this checklist. It's also TASKS 5.6, and the results go in `claude/notes/TASKS.md`.

- [ ] Join from Minecraft with a whitelisted account at the `ServerAddress`.
- [ ] A non-whitelisted account is refused ("You are not white-listed on this server").
- [ ] `mc players add <name>` while running: they can join within about a minute.
- [ ] (from an allowed address) `mc connections` shows the refused attempt and the successful join, with their public IPs.
- [ ] IP filtering: you can join, but a phone hotspot can't even see the server in the list.
- [ ] `mc ips off`, rejoin, `mc ips add <yourname>`, `mc ips on` works.
- [ ] A `--creative --seed 12345` world starts in creative with that seed (`/seed`).
- [ ] After 15+ minutes of play, `mc backups` lists an `auto/` backup and the Health dashboard shows it.
- [ ] `mc world save test` creates a `manual/` backup.
- [ ] `mc stop` finishes with "Final backup saved", and `mc backups` lists a `shutdown/` backup.
- [ ] `mc start` again: your builds are still there (the world was restored from S3).
- [ ] A scheduled start and stop happen at the right times. Add a one-off session 30 minutes out with `mc schedule edit` to test this quickly.
- [ ] `mc start --update` reports the current version (nothing to update).
- [ ] The console runbook **Minecraft-friends-Start** works (Systems Manager, then Automation, then Execute automation).
- [ ] Measure the time from `mc start` to "Ready!" and adjust `start_early_minutes` in the schedule if needed.

Things only a real deploy can confirm (see `claude/notes/TASKS.md`, "Open items"):
- whether the EIP is attached before ECS starts
- the per-container stop timeouts
- the casing of the scheduler's ECS input

## Updating later

Change code or `server.yaml`, then:

```bash
scripts/mc stop      # deploys refuse to run while the server is on
scripts/mc deploy    # = npm ci && npx cdk deploy in src/CDK
```

## Removing everything

```bash
scripts/mc stop
cd src/CDK && npx cdk destroy
```

`destroy` deliberately **keeps** the following, so the world survives:
- the backup bucket
- the Elastic IP
- the SSM settings
- the RCON secret

Delete them by hand (S3, EC2 Elastic IPs, Systems Manager Parameter Store `/minecraft/<server>/`, Secrets Manager) if you really want them gone. Releasing the Elastic IP gives up the address forever.
