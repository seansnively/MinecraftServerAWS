# Claude capabilities for the Minecraft server

<!-- guides-nav -->
> **Guides:** [Home](../../README.md) · [Get the files](../../docs/GET_THE_FILES.md) · [Getting started (Mac)](../../docs/GETTING_STARTED.md) · [Windows: Command Prompt](../../docs/WINDOWS_CMD.md) · [Windows: PowerShell](../../docs/WINDOWS_POWERSHELL.md) · [Quick answers](../../docs/QUICK_REFERENCE.md) · [Operator guide](../../docs/OPERATOR_GUIDE.md) · [First deploy](../../docs/FIRST_DEPLOY.md) · [Developer guide](../../docs/DEVELOPER_GUIDE.md) · **Claude skills**
<!-- /guides-nav -->

Claude Code skills that let Claude operate the server for you in plain language ("start the server", "add Steve", "we play Fridays 7–11pm now", "make a new world for 26.4"). They drive the same `mc` commands a person would use, so everything Claude can do is visible and repeatable.

| Skill | Handles |
|---|---|
| `minecraft-server-control` | start, stop, status, address, logs, which server (`mc servers`) |
| `minecraft-schedule` | plain-language schedule changes → validated YAML → saved |
| `minecraft-players` | player list, admins, IP filtering, who tried to connect |
| `minecraft-worlds` | worlds, backups, restores, version holds and upgrades |
| `minecraft-server-admin` | size, render distance and other settings, deploys, costs (owner only, always confirmed) |

## Using them
- **In this repository:** they're already linked under `.claude/skills/`, so Claude Code picks them up when started here.
- **Everywhere on your computer:** copy or link them into your personal skills folder:
  ```bash
  mkdir -p ~/.claude/skills
  for s in claude/capabilities/minecraft-*; do ln -sfn "$PWD/$s" ~/.claude/skills/; done
  ```
  On Windows, copy the `minecraft-*` folders into `%USERPROFILE%\.claude\skills\`.

## Requirements
The same as for running `mc` by hand: the project folder ([Getting the files](../../docs/GET_THE_FILES.md)), the AWS CLI, `aws login`, and the operator policy attached (see the [Operator guide](../../docs/OPERATOR_GUIDE.md); Windows: [Command Prompt](../../docs/WINDOWS_CMD.md) or [PowerShell](../../docs/WINDOWS_POWERSHELL.md)). Claude can't sign in for you. When the sign-in expires, it will ask you to run `aws login`.

## Safety built into the skills
- Claude confirms before starting the server (it costs money), stopping a running server, turning IP filtering off or on, deleting a world, upgrading a world, making someone an admin, or deploying.
- Schedule edits are validated before saving, and shown to you first.
- Claude never calls AWS APIs directly to start or stop the server; it always goes through `mc`.
