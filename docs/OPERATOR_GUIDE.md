# Running the Minecraft server

<!-- guides-nav -->
> **Guides:** [Home](../README.md) · [Get the files](GET_THE_FILES.md) · [Getting started (Mac)](GETTING_STARTED.md) · [Windows: Command Prompt](WINDOWS_CMD.md) · [Windows: PowerShell](WINDOWS_POWERSHELL.md) · [Quick answers](QUICK_REFERENCE.md) · **Operator guide** · [First deploy](FIRST_DEPLOY.md) · [Developer guide](DEVELOPER_GUIDE.md) · [Claude skills](../claude/capabilities/README.md)
<!-- /guides-nav -->

This guide is for whoever runs the server day to day. You don't need to know AWS. You'll type a few short commands; each one is shown exactly.

> **Tip:** if you use Claude Code, it can do all of this for you. Just ask, e.g. "start the Minecraft server" or "add Steve to the whitelist". See [the Claude capabilities](../claude/capabilities/README.md).

New here? Follow [getting started](GETTING_STARTED.md). Just need a quick answer? See the [quick reference FAQ](QUICK_REFERENCE.md).

## Contents
- [One-time setup](#one-time-setup)
- [Everyday commands](#everyday-commands)
- [The schedule](#the-schedule)
- [Players and admins](#players-and-admins)
- [Worlds](#worlds)
- [Backups and restoring](#backups-and-restoring)
- [Minecraft updates](#minecraft-updates)
- [Without the command line: console buttons](#without-the-command-line-console-buttons)
- [Emails you might get](#emails-you-might-get)
- [Troubleshooting](#troubleshooting)

## One-time setup

1. **Install the AWS CLI**
   - Mac: `brew install awscli`
   - Windows: download "AWS CLI MSI installer for Windows" from aws.amazon.com/cli, then run it.
2. **Sign in:** run `aws login` (or `aws sso login` if that's what you were given) and follow the browser prompt. Do this again whenever a command says you're not signed in.
3. **Get the scripts.** You need the `scripts` folder of this project:
   - Mac/Linux: `scripts/mc`
   - Windows: `scripts\mc.ps1` and `scripts\mc.cmd`
4. **Tell the scripts which server is yours.** This finds it on its own when the AWS account has only one:
   ```
   mc setup
   ```
   If it lists several, use the name the owner gives you: `mc setup <name>`. `mc servers` lists them any time.

You need the project folder on your computer first: see [Getting the files](GET_THE_FILES.md).

In the examples below, Mac users type `scripts/mc …` from the project folder, or just `mc …` if it's on your PATH. Windows users type `mc …` from the `scripts` folder in Command Prompt or PowerShell.

## Everyday commands

| What you want | Type |
|---|---|
| Is it on? Who can join? What's next? | `mc status` |
| The address for Minecraft | `mc address` |
| Turn it on now | `mc start` |
| Turn it on, and update Minecraft first if there's a new version | `mc start --update` |
| Turn it off now | `mc stop` |
| Watch what the server is doing | `mc logs` (Ctrl-C to quit) |

- **Starting** takes 3–6 minutes. The command waits and tells you when players can join.
- **Stopping** takes 1–3 minutes, because it saves and backs up the world first.
- **Players connect** in Minecraft: **Multiplayer → Add Server**, then paste the address from `mc address`. Their own internet address must also be allowed (`mc ips add`).
- **Manual and scheduled use don't conflict.**
  - If you start it by hand outside the schedule, it keeps running until you stop it or the next scheduled close.
  - If you stop it during a scheduled session, it stays off until the next scheduled start.
  - It never turns itself off for being empty. You'll get a reminder email if it runs for 8 hours.

## The schedule

See it with `mc schedule show`, and change it with `mc schedule edit`. Your text editor opens (Notepad on Windows). When you save and close, the schedule is checked: if there's a mistake you'll see exactly what's wrong and can fix it, and nothing changes until it's valid. Changes take effect within a minute.

```yaml
# All times are US Eastern. Daylight saving is handled automatically.
timezone: America/New_York
start_early_minutes: 10       # the server boots this long before the open time

weekly:
  friday:   ["19:00-23:00"]                   # 7pm to 11pm
  saturday: ["14:00-18:00", "20:00-01:00"]    # two sessions; the second ends at 1am Sunday

one_off:                                      # extra sessions on specific dates
  - date: 2026-12-26
    window: "12:00-20:00"

skip:                                         # cancel the weekly session on these dates
  - 2026-12-25
```

Rules:
- Use **24-hour time in quotes**: `"19:00-23:00"`, not 7pm.
- If a session ends "earlier" than it starts (e.g. `"20:00-01:00"`), it ends the next day.
- **Don't use times between 2:00 and 2:59 AM.** Daylight saving can skip or repeat that hour.
- Sessions can't overlap and must be at least 30 minutes long.
- Day names are full English words (`monday` … `sunday`).
- To test a schedule file without saving it: `mc schedule check my-schedule.yaml`. To check and save one in a single step: `mc schedule set my-schedule.yaml`.

The update check runs about 20 minutes before each session, and the server starts `start_early_minutes` before the open time.

## Players and admins

| What you want | Type |
|---|---|
| See who can join (admins are marked) | `mc players` |
| Let someone join | `mc players add Steve` |
| Remove someone | `mc players remove Steve` |
| Make someone an admin (can use commands like `/gamemode`) | `mc players op Steve` |
| Take admin away | `mc players deop Steve` |

- Use their **Minecraft Java Edition username**, not an Xbox gamertag.
- If the server is running, changes apply within about a minute.
- Removed players should be kicked (not yet confirmed on a live server).

### Who tried to connect, and IP filtering

| What you want | Type |
|---|---|
| Who tried to connect (username, IP, outcome) | `mc connections` or `mc connections 72` (hours) |
| Is IP filtering on? Which addresses are allowed? | `mc ips` |
| Allow the address a player last joined from | `mc ips add Steve` |
| Allow an address directly | `mc ips add 1.2.3.4 Steve` |
| Only let allowed addresses connect / let any connect | `mc ips on` / `mc ips off` |

IP filtering starts **on** with nobody allowed, so add each player's address first. With it on, blocked addresses never reach the server, so they don't show in `mc connections`. Names marked FAILED were never verified and may be fake. It is IPv4 only, up to 40 addresses, and home addresses change from time to time.

## Worlds

A server can keep several worlds; one is "active". World names end with the Minecraft version they were **created** on, e.g. `main-26.3`.

| What you want | Type |
|---|---|
| List worlds (shows created/last version, last played) | `mc world list` |
| Pick a world and one of its saves from a numbered list | `mc world select` |
| Start a brand-new survival world on the newest Minecraft | `mc world new adventure` (makes `adventure-26.4`, for example) |
| Creative, with a seed | `mc world new build --creative --seed 12345` |
| Start a new world on a specific version | `mc world new retro --version 26.2` |
| Switch to another world | `mc world load main-26.3` |
| Switch and let it update to the newest Minecraft | `mc world load main-26.3 --upgrade` |
| Delete a world you no longer want | `mc world delete creative-26.1` |

- **Stop the server first** when creating or switching worlds. The command tells you if you forgot.
- **Loading an old world keeps it on its own version** and pauses automatic updates while it's active, so it isn't upgraded by surprise. Use `--upgrade` if you do want it upgraded. Upgrading is one-way, but a backup from before the upgrade is kept for 60 days.
- **Deleting a world** asks you to type its name. Its newest backup stays in a trash folder for 30 days.

### When a new Minecraft version comes out
- **Keep playing your world on the new version:** do nothing. It updates before the next scheduled session, and you get an email.
- **Start fresh on the new version and keep the old world as it is:**
  ```
  mc stop
  mc world new adventure
  mc start
  ```
  To go back later: `mc stop`, then `mc world load main-26.3`, then `mc start`.

## Backups and restoring

Backups happen automatically:

| Kind | When | Kept |
|---|---|---|
| auto | every 15 minutes while someone is playing | the newest 4 |
| shutdown | every time the server stops | 60 days |
| pre-update | right before a Minecraft update | 60 days |
| manual | when you run `mc world save [label]` | forever |

Before something risky (a big build, the End fight), run `mc world save before-dragon`.

**To go back to an earlier backup:**
```
mc stop
mc backups                      # find the one you want, copy its worlds/... name
mc restore worlds/friends/main-26.3/shutdown/2026-11-27T04-00-00Z_26.3.tar.gz
mc start
```
`mc restore latest` undoes a pending restore choice.

## Minecraft updates

| What you want | Type |
|---|---|
| Current version, update setting, newest release | `mc version` |
| Pause automatic updates (e.g. during a long project) | `mc version hold on` |
| Resume them | `mc version hold off` |

If a new version needs a newer server image, the update is skipped and the owner gets an email. The server keeps running the current version.

## Without the command line: console buttons

1. Sign in to the AWS console. Make sure the region is **N. Virginia (us-east-1)**.
2. Open **Systems Manager → Automation → Execute automation**.
3. Choose the **Owned by me** tab, then **Minecraft-friends-Start** (or **-Stop**), then **Execute**.

The **dashboards** are in **CloudWatch → Dashboards**:
- **Minecraft-friends-Health:** players, lag, backups, problems.
- **Minecraft-friends-Costs:** spending.

## Emails you might get

| Subject / alarm | What it means | What to do |
|---|---|---|
| Minecraft updated to X | The world will open on the new version | Nothing; the old version's backup is kept |
| Minecraft X is available | A new version exists (notify mode) | `mc start --update` when ready |
| Minecraft did not start: version too old | The world was saved on a newer version than the server is set to | `mc world load <world>`, then `mc start` |
| Minecraft restored an older backup | The newest backup was damaged, so an older one was used | Check your recent builds; nothing else |
| Minecraft restore failed | No usable backup; the server was turned off to protect the world | Ask the owner (check `mc logs restore`) |
| backup-stale / backup-failures | Backups aren't working while the server runs | `mc logs backup`; tell the owner if it continues |
| lag | The server is struggling | Ask the owner about `size: large` |
| running-long | It's been on 8+ hours | `mc stop` if nobody's playing |
| schedule-errors / schedule sync errors | A scheduled start/stop didn't happen | `mc status`; start/stop by hand |
| Minecraft schedule NOT updated | Your schedule edit had a mistake; the old one is still active | `mc schedule edit` and fix it |
| The Minecraft server … stopped unexpectedly | It crashed; ECS restarts it | If it repeats, `mc logs` and tell the owner |
| AWS Budgets | Spending is at 80% of the budget, or forecast over it | Check the Costs dashboard |

## Troubleshooting

| Problem | Try |
|---|---|
| "you are not signed in to AWS" | `aws login` |
| "can't find the stack" | Wrong server name: `mc setup <name>`. Or not deployed yet. |
| A player can't join: "not white-listed" | `mc players add <exact Java username>` |
| A player can't join: "can't connect" | Is it on? `mc status`. Is the address right? `mc address` |
| Start takes longer than 10 minutes | `mc status`, then `mc logs restore` and `mc logs`. AWS sometimes takes a while to find a machine. |
| "the server is running. Stop it first" | `mc stop`, then repeat the command |
