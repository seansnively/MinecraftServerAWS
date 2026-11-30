---
name: minecraft-server-control
description: Start, stop and check the AWS-hosted Minecraft server (status, address, logs) with the project's `mc` command. Use when the user asks to turn the Minecraft server on/off, whether it is running, who can join right now, the server address/IP, or why it won't start.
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
| Start | `mc start` | Waits 3–6 min until "Ready!". Run it in the background or with a long timeout (≥ 15 min) |
| Start + update Minecraft first | `mc start --update` | Only when the user asks to update |
| Stop | `mc stop` | Saves, takes a final backup, then stops (1–3 min) |
| Logs | `mc logs [minecraft\|backup\|restore\|update]` | Follows forever: use a timeout, or read for ~20 s and summarize |

## Rules
- **Stopping kicks everyone.** If `mc status` shows it RUNNING and the user didn't clearly ask to stop it now, confirm first.
- Starting outside the schedule is fine. The server then runs until a manual stop or the next scheduled close, and it never stops itself for being empty. Mention this when you start it outside a session.
- After `mc start`, report the address. After `mc stop`, confirm the "Final backup saved" line appeared; if it warns that no final backup was found, tell the user and check `mc logs backup`.
- If start takes more than 10 minutes, check `mc status` and `mc logs restore`, then `mc logs`, and explain what you find. Don't retry in a loop.
- "Minecraft did not start: version too old" means the world was saved on a newer version. Fix it with `mc world load <active-world>` (see the minecraft-worlds skill), then start again.
