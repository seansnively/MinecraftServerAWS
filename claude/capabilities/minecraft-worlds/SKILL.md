---
name: minecraft-worlds
description: Manage worlds, backups, restores and Minecraft version updates on the AWS Minecraft server with `mc world`, `mc backups`, `mc restore` and `mc version`. Use when the user wants a new world (e.g. for a new Minecraft version), to switch worlds, save/backup now, roll back, delete a world, or pause/resume updates.
---

# Minecraft worlds, backups and versions

Run through the `mc` script (see minecraft-server-control). World ids are `<name>-<version it was created on>`, e.g. `main-26.3`. Exactly one world is active.

| Intent | Run |
|---|---|
| List worlds | `mc world list` |
| New world on the newest release | `mc world new <name>` (lowercase, digits, hyphens; ≤ 24 chars) |
| New world on a specific version | `mc world new <name> --version 26.2` |
| Creative and/or a seed | `mc world new <name> --creative --seed <seed>` |
| Interactive picker (world, then save) | `mc world select` is for people; use `world load` + `backups` + `restore` yourself |
| Switch world (keeps its own version, pauses updates) | `mc world load <world-id>` |
| Switch and allow upgrading it | `mc world load <world-id> --upgrade` |
| Backup now, kept forever | `mc world save [label]` |
| Delete a world | `mc world delete <world-id>` (asks to type the id) |
| List backups | `mc backups [world-id]` |
| Roll back on next start | `mc restore <worlds/... key>`; `mc restore latest` to undo |
| Version info | `mc version` |
| Pause / resume auto-updates | `mc version hold on` / `mc version hold off` |

## Rules
- `world new`, `world load` and `restore` need the server **stopped**. If it's running, say so and offer to `mc stop` first (stopping kicks players; confirm). Offer `mc start` afterwards.
- **Upgrades are one-way.** Before `--upgrade` or releasing a hold, tell the user an upgraded world can't be opened on the old version again. A pre-update backup is kept for 60 days.
- "New Minecraft version, fresh world, keep the old one": `mc stop`, then `mc world new <name>`, then `mc start`. The old world stays loadable with `mc world load`.
- Restoring a save from an older Minecraft version runs the server on that version and pauses updates. This is how an upgrade is undone (pick the `pre-update` save).
- **Deleting is destructive.** Confirm with the user by world id. Then pipe the confirmation, because the command reads it from stdin: `printf '%s\n' <world-id> | mc world delete <world-id>`. The newest backup stays in the trash for 30 days. The active world can't be deleted.
- Rolling back: list with `mc backups`, show the user the candidates with their dates (newest last; times are UTC in the key), let them pick, then `mc stop`, `mc restore <key>`, `mc start`. Mention that progress after that backup is lost from the active copy, though the later backups still exist.
- Backup kinds:
  - `auto`: every 15 minutes, newest 4 kept
  - `shutdown`: 60 days
  - `pre-update`: 60 days
  - `manual`: forever
