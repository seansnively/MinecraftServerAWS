# Minecraft Server on AWS

<!-- guides-nav -->
> **Guides:** **Home** · [Get the files](docs/GET_THE_FILES.md) · [Getting started (Mac)](docs/GETTING_STARTED.md) · [Windows: Command Prompt](docs/WINDOWS_CMD.md) · [Windows: PowerShell](docs/WINDOWS_POWERSHELL.md) · [Quick answers](docs/QUICK_REFERENCE.md) · [Operator guide](docs/OPERATOR_GUIDE.md) · [First deploy](docs/FIRST_DEPLOY.md) · [Developer guide](docs/DEVELOPER_GUIDE.md) · [Claude skills](claude/capabilities/README.md)
<!-- /guides-nav -->

A vanilla **Minecraft Java Edition** server on AWS that runs only when you want it to and costs about **$6 a month** for a small group (6–8 players, a few hours a week).

- **Fixed address:** one Elastic IP, so players save the server once and it never changes.
- **Runs on a schedule:** a plain-English `schedule.yaml` in US Eastern time, plus manual `mc start` / `mc stop` or console buttons.
- **Only invited players:** online-mode Microsoft accounts plus an enforced whitelist, editable while the server runs. IP filtering (`mc ips`) is on by default, so other traffic never reaches the server.
- **Stays up to date:** about 20 minutes before each scheduled session it checks for a new Minecraft release. It takes a backup first, then upgrades.
- **Never loses the world:**
  - a backup to S3 every 15 minutes (the newest 4 are kept)
  - a final backup at every shutdown and before every update, both kept for 60 days
  - manual backups, kept forever
- **Several worlds:** worlds are named after the version they were created on, e.g. `main-26.3` or `survival-26.4`. Start a fresh world when a new version comes out and keep the old one.
- **Dashboards and email alerts:** server health, players, lag, backups, schedule problems, crashes, and spending against a monthly budget.

Built with **TypeScript CDK** (CloudFormation) and **Java 25**, on ECS with a Graviton EC2 instance. The instance exists only while the server is on.

## Documentation

| If you want to… | Read |
|---|---|
| Get the files onto your computer (download or Git) | [docs/GET_THE_FILES.md](docs/GET_THE_FILES.md) |
| **Start here: step by step (Mac)** | [docs/GETTING_STARTED.md](docs/GETTING_STARTED.md) |
| Deploy it the first time | [docs/FIRST_DEPLOY.md](docs/FIRST_DEPLOY.md) |
| Run the server day to day (no technical background needed) | [docs/OPERATOR_GUIDE.md](docs/OPERATOR_GUIDE.md) |
| Get a quick answer (FAQ, non-technical) | [docs/QUICK_REFERENCE.md](docs/QUICK_REFERENCE.md) |
| Run the server from Windows (copy-paste, non-technical) | [PowerShell](docs/WINDOWS_POWERSHELL.md) · [Command Prompt](docs/WINDOWS_CMD.md) |
| Change or extend the code | [docs/DEVELOPER_GUIDE.md](docs/DEVELOPER_GUIDE.md) |
| Have Claude run it for you | [claude/capabilities/README.md](claude/capabilities/README.md) |
| See why it's built this way | [claude/notes/research.md](claude/notes/research.md), [claude/notes/decisions.md](claude/notes/decisions.md), [claude/notes/design.md](claude/notes/design.md) |

## How it works (one paragraph)

Everything that turns the server on or off changes one number: the ECS service's desired count, 0 or 1. That includes the schedule, `mc start/stop`, the console runbooks and Claude.

When it becomes 1:
1. ECS launches an instance of the configured size (`m8g.xlarge` for `large`). Its boot script attaches the Elastic IP.
2. An init container restores the active world from S3.
3. Minecraft starts, followed by a Java sidecar that backs up every 15 minutes over RCON (localhost only).

When it becomes 0:
1. The sidecar kicks players, saves, and uploads a final backup.
2. Minecraft stops, and the instance is terminated.

Between sessions you pay only for the Elastic IP and a little S3 storage.

## Repository layout

```
scripts/            mc (Mac/Linux), mc.ps1 + mc.cmd (Windows): the operator commands
src/CDK/            CDK app + MinecraftServer construct, config/server.yaml, config/schedule.yaml, tests
src/app/            Java 25 (Gradle): common library, sidecar (restore/backup/update), Lambdas (schedule)
claude/notes/       research, decisions, design, task list
claude/capabilities Claude skills for operating the server
docs/               guides
```

## Tests

```bash
cd src/CDK && npm ci && npm test              # CDK construct + operator script tests
cd src/app && ./gradlew build                 # Java unit tests
cd src/app && ./gradlew integrationTest       # real Minecraft server in Docker (needs Colima/Docker)
```
