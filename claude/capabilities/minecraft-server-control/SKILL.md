---
name: minecraft-server-control
description: Start, stop and check the AWS-hosted Minecraft server (status, address, logs, which servers exist) with the project's `mc` command. Use when the user asks to turn the Minecraft server on/off, whether it is running or still costing money, the server address/IP, which server to control, or why it won't start.
---

# Minecraft server: start, stop, status

The server is controlled only through the project's `mc` script, which wraps the AWS CLI. Never call ECS/EC2 APIs directly to start or stop it: everything must go through the service's desired count, which `mc` handles.

## Find the command
- Mac/Linux: `scripts/mc` from the repository root (or `mc` if it's on PATH).
- Windows: `scripts\mc.cmd` (or `powershell -File scripts\mc.ps1`).
- If a command says "no server selected", run `mc setup` (it picks the server when the account has only one). If it lists several, `mc servers` shows the names; ask the user which one (it is `serverName` in `src/CDK/config/server.yaml`).
- If it says "not signed in to AWS", tell the user to run `aws login` (it opens a browser). You can't do this for them.

## Commands

| Intent | Run | Notes |
|---|---|---|
| Is it on? | `mc status` | Shows state, address, active world, version, next scheduled sessions |
| Address for players | `mc address` | Players use Multiplayer → Add Server |
| Which servers exist | `mc servers` | Marks the selected one; `mc setup <name>` switches |
| Start | `mc start` | Waits until "Ready!" (about 2 min measured; allow up to 10). Run it in the background or with a long timeout (≥ 15 min) |
| Start + update Minecraft first | `mc start --update` | Only when the user asks to update |
| Stop | `mc stop` | Saves, takes a final backup, then stops (1–3 min) |
| Logs | `mc logs [minecraft\|backup\|restore\|update]` | Follows forever: use a timeout, or read for ~20 s and summarize |

## Rules
- **Starting costs money** and nothing stops it automatically. Start only when the user clearly asked; otherwise confirm first.
- **Stopping kicks everyone.** If `mc status` shows it RUNNING and the user didn't clearly ask to stop it now, confirm first.
- There is currently no schedule, so the server only runs when started and **never stops itself**, even when empty (about $0.18/hour on `large`). After starting it, remind the user to stop it when they're done.
- After `mc stop`, the EC2 instance is removed by ECS managed scaling about 15-30 minutes later (measured 27 min). If the user asks whether anything is still running or costing money, explain this rather than treating a lingering instance as a fault; never terminate it yourself.
- After `mc start`, report the address. After `mc stop`, confirm the "Final backup saved" line appeared; if it warns that no final backup was found, tell the user and check `mc logs backup`.
- If start takes more than 10 minutes, check `mc status` and `mc logs restore`, then `mc logs`, and explain what you find. Don't retry in a loop.
- "Minecraft did not start: version too old" means the world was saved on a newer version. Fix it with `mc world load <active-world>` (see the minecraft-worlds skill), then start again.
