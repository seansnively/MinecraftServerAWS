# Running the Minecraft server from Windows (PowerShell)

<!-- guides-nav -->
> **Guides:** [Home](../README.md) · [Get the files](GET_THE_FILES.md) · [Getting started (Mac)](GETTING_STARTED.md) · [Windows: Command Prompt](WINDOWS_CMD.md) · **Windows: PowerShell** · [Quick answers](QUICK_REFERENCE.md) · [Operator guide](OPERATOR_GUIDE.md) · [First deploy](FIRST_DEPLOY.md) · [Developer guide](DEVELOPER_GUIDE.md) · [Claude skills](../claude/capabilities/README.md)
<!-- /guides-nav -->

This guide is for the server admin on a Windows PC. You don't need to know any programming: copy each grey box, paste it into PowerShell, and press **Enter**.

Prefer Command Prompt? Use [WINDOWS_CMD.md](WINDOWS_CMD.md) instead. Both do the same thing.

> **Money:** the server costs about **18 cents an hour while it's on**. It never turns itself off. **Always run `stop` when you're done playing.**

---

## Part 1: One-time setup (about 15 minutes)

### 1. Open PowerShell

Click **Start**, type **PowerShell**, and click **Windows PowerShell**. A blue or black window opens: this is where you paste.

### 2. Install the AWS tool

Paste this. Windows may ask "Do you want to allow this app to make changes?": click **Yes**.

```
winget install --id Amazon.AWSCLI -e --accept-source-agreements --accept-package-agreements
```

> **If that says `winget` is not recognized:** download the installer from **https://awscli.amazonaws.com/AWSCLIV2.msi**, open it, and click **Next** on every screen, then **Install** and **Finish**.

When it's installed, **close PowerShell and open it again** (the new tool only shows up in a new window).

Check it works:

```
aws --version
```

You should see a line starting with `aws-cli/2`. If you see "not recognized", close the window, open a new one, and try again.

### 3. Sign in to AWS

Paste this, then press **Enter**:

```
aws configure set region us-east-1
aws login
```

A browser window opens. Sign in with the **AWS username and password the server owner gave you**, then go back to PowerShell. It should say you are signed in.

> **When to do this again:** the sign-in lasts about 12 hours. If a command says your session or token **expired**, run `aws login` again.

### 4. Get the server tools

Follow **[Getting the files onto your computer](GET_THE_FILES.md)**. The easiest way is to download a ZIP, with no extra tools needed. When you're done, you'll have a folder called `MinecraftServerAWS` in your home folder (`C:\Users\YOURNAME\MinecraftServerAWS`).

Already have Git? Just paste this:

```
cd ~
git clone https://github.com/seansnively/MinecraftServerAWS.git
```

### 5. Pick the server

```
cd ~\MinecraftServerAWS\scripts
.\mc.ps1 setup
```

If you see **"running scripts is disabled on this system"**, paste this once, then run `.\mc.ps1 setup` again:

```
Set-ExecutionPolicy -Scope CurrentUser RemoteSigned -Force
```

(This lets PowerShell run scripts you downloaded yourself. It only affects your Windows account.)

If you then see **"is not digitally signed"** (this happens when you downloaded the ZIP), paste this once, then run `.\mc.ps1 setup` again:

```
Get-ChildItem -Recurse ~\MinecraftServerAWS | Unblock-File
```

This finds the server on its own. You should see **Found one server: SERVERNAME** and then **OK: mc now controls 'SERVERNAME'**.

- **SERVERNAME** is the name of the server, picked by the owner when it was built. It is not a world: worlds are the saves that run on the server (like `build-26.3`), and you manage them with the `world` commands below.
- **If it lists more than one server**, ask the owner which one is yours, then run `.\mc.ps1 setup SERVERNAME` with that name.
- **To see the server names any time:** `.\mc.ps1 servers`

Check it worked:

```
.\mc.ps1 status
```

You should see the server's status (STOPPED or RUNNING) and its address. **Setup is done.**

---

## Part 2: Every time you open PowerShell

Go to the tools folder first:

```
cd ~\MinecraftServerAWS\scripts
```

Then use any command below.

---

## Part 3: The commands

**Server must be:** tells you when a command works.
- **any time**: works whether the server is on or off.
- **stopped**: run `.\mc.ps1 stop` first. The command will refuse if the server is on.
- **running**: only useful while the server is on.

### Turning the server on and off

| What you want | Paste this | Server must be |
|---|---|---|
| Is it on? What's the address? | `.\mc.ps1 status` | any time |
| Just the address for Minecraft | `.\mc.ps1 address` | any time |
| Which servers are there? | `.\mc.ps1 servers` | any time |
| Switch to another server | `.\mc.ps1 setup SERVERNAME` | any time |
| Turn it on | `.\mc.ps1 start` | stopped |
| Turn it off | `.\mc.ps1 stop` | running |

- **start** waits until it prints **Ready**. It usually takes 2-5 minutes. Then players can join at the address.
- **stop** disconnects everyone, saves the world and takes a backup. Wait until you see **Final backup saved**. If you see a warning instead, send it to the owner.

### Who can play

Two lists decide who gets in. A new friend needs to be on **both**.

| What you want | Paste this | Server must be |
|---|---|---|
| See the player list | `.\mc.ps1 players` | any time |
| Add a player | `.\mc.ps1 players add THEIRNAME` | any time |
| Remove a player | `.\mc.ps1 players remove THEIRNAME` | any time |
| Make someone an admin | `.\mc.ps1 players op THEIRNAME` | any time |
| Take admin away | `.\mc.ps1 players deop THEIRNAME` | any time |

- **THEIRNAME** is their Minecraft Java username, exactly as it appears in the game.
- If the server is on, changes take effect within about **1 minute**. Someone you remove is kicked within about a minute.
- Admins can use commands like `/gamemode` and `/ban` in the game. Only give it to people you trust.

### Which internet addresses can connect (IP filtering)

The server ignores every internet address that isn't on this list, so random people on the internet can't even reach it.

| What you want | Paste this | Server must be |
|---|---|---|
| See allowed addresses | `.\mc.ps1 ips` | any time |
| Allow an address | `.\mc.ps1 ips add 1.2.3.4 THEIRNAME` | any time |
| Allow the address a player last joined from | `.\mc.ps1 ips add THEIRNAME` | any time (they must have joined before) |
| Stop allowing one | `.\mc.ps1 ips remove THEIRNAME` | any time |
| Let **any** address connect | `.\mc.ps1 ips off` | any time |
| Only allowed addresses again | `.\mc.ps1 ips on` | any time |

- Changes work **instantly**.
- To find someone's address: have them search **"what is my IP"** at home and send you the number that looks like `1.2.3.4`.
- Home addresses change now and then. If a friend suddenly can't connect, this is usually why: add their new address.
- If you use `ips off`, **always** run `ips on` afterwards. While it's off, anyone can reach the server (only people on the player list can actually play).

**Easiest way to add a friend's address** (no need to ask for their IP):

1. `.\mc.ps1 players add THEIRNAME`, then `.\mc.ps1 start` (if it isn't on)
2. `.\mc.ps1 ips off`
3. Ask them to join the server once.
4. `.\mc.ps1 ips add THEIRNAME`
5. `.\mc.ps1 ips on`

### Who tried to connect

| What you want | Paste this | Server must be |
|---|---|---|
| Attempts in the last 24 hours | `.\mc.ps1 connections` | any time |
| Attempts in the last 3 hours | `.\mc.ps1 connections 3` | any time |

- Shows the Minecraft name, address, and **JOINED**, **REFUSED** (not on the player list) or **FAILED** (didn't finish signing in; trying again usually works).
- Only shows attempts made while the server was on. Addresses blocked by IP filtering never reach the server, so they don't show up here.

### Worlds

Each world's name ends with the Minecraft version it was made in (for example `build-26.3`).

| What you want | Paste this | Server must be |
|---|---|---|
| List all worlds | `.\mc.ps1 world list` | any time |
| New survival world | `.\mc.ps1 world new NAME` | stopped |
| New creative world | `.\mc.ps1 world new NAME --creative` | stopped |
| New world from a seed | `.\mc.ps1 world new NAME --seed 12345` | stopped |
| Switch to another world | `.\mc.ps1 world load WORLDNAME` | stopped |
| Pick a world and a save from a list | `.\mc.ps1 world select` | stopped |
| Save a backup that's kept forever | `.\mc.ps1 world save LABEL` | any time |
| Delete a world | `.\mc.ps1 world delete WORLDNAME` | any time (not the one in use) |

- **NAME**: lowercase letters, numbers and dashes only, like `castle` or `summer-trip`. The version is added for you.
- **WORLDNAME**: the full name from `world list`, like `build-26.3`.
- Your switch takes effect at the next `.\mc.ps1 start`.
- **world save** while the server is on saves right now. While it's off, it keeps the last save forever.
- **world delete** asks you to type the world's name to confirm. Its newest backup stays in the trash for 30 days, so the owner can still get it back.

### Backups

The server backs itself up every 15 minutes while people are playing (the last 4 are kept), and again every time it stops (kept 60 days).

| What you want | Paste this | Server must be |
|---|---|---|
| List backups of the current world | `.\mc.ps1 backups` | any time |
| List backups of another world | `.\mc.ps1 backups WORLDNAME` | any time |
| Go back to an older backup | `.\mc.ps1 restore BACKUP` | stopped |

- **BACKUP** is the long line starting with `worlds/` from `.\mc.ps1 backups`. Copy the whole thing.
- The world goes back to that point at the next `.\mc.ps1 start`.
- Only the last 4 automatic backups are kept. If you might want today's world back later, run `world save` first.
- Easier: `.\mc.ps1 world select` lets you pick from numbered lists instead.

### Minecraft version and updates

| What you want | Paste this | Server must be |
|---|---|---|
| Which version are we on? | `.\mc.ps1 version` | any time |
| Pause automatic updates | `.\mc.ps1 version hold on` | any time |
| Allow automatic updates again | `.\mc.ps1 version hold off` | any time |
| Check for an update, then start | `.\mc.ps1 start --update` | stopped |

- Updates only happen when you use `start --update`, never while people are playing. A backup is always taken first.
- Hold updates if your friends' Minecraft hasn't updated yet. Everyone must be on the same version as the server.

### When something's wrong

| What you want | Paste this | Server must be |
|---|---|---|
| Watch the server's messages live | `.\mc.ps1 logs` | running |
| Watch the backup messages | `.\mc.ps1 logs backup` | running |
| Watch the start-up messages | `.\mc.ps1 logs restore` | running |
| See every command | `.\mc.ps1 help` | any time |

- Logs keep scrolling. Press **Ctrl+C** to stop watching (the server keeps running).

### Not on Windows

- **Changing the server size or settings** (`deploy`) needs extra developer tools. Do it from the owner's Mac.
- **Play schedule:** there is none right now. The server only runs when you start it.

---

## Quick recipes

**A play session**
```
.\mc.ps1 start
```
...play... then:
```
.\mc.ps1 stop
```

**Add a friend:** see "Easiest way to add a friend's address" above.

**Start a fresh creative world**
```
.\mc.ps1 stop
.\mc.ps1 world new NAME --creative
.\mc.ps1 start
```

**Common messages**

| You see | It means | Do this |
|---|---|---|
| `cannot be loaded` or `not digitally signed` | Windows is being careful with downloaded files | Do the two fixes in Part 1, step 5 |
| `no server selected` | The tools don't know which server to use | `.\mc.ps1 setup` |
| `is not recognized` | You're not in the tools folder, or the tools aren't installed | `cd ~\MinecraftServerAWS\scripts`, then try again. Still broken: redo Part 1, steps 2 and 4 |
| `The system cannot find the path specified` / `Cannot find path` | The folder isn't where the guide expects | Check it's at `C:\Users\YOURNAME\MinecraftServerAWS` (see [Getting the files](GET_THE_FILES.md)) |
| `expired` or `Unable to locate credentials` | Your AWS sign-in ran out | `aws login` |
| `the server is running. Stop it first` | That command needs the server off | `.\mc.ps1 stop`, then try again |
| `IP filtering is on and no addresses are allowed` | Nobody can connect yet | Add an address (see above) |
| A friend gets "Connection timed out" | Their address isn't allowed | Add their address (see above) |
| A friend gets "You are not white-listed" | They're not on the player list | `.\mc.ps1 players add THEIRNAME` |
