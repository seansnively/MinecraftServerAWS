# Getting started, step by step

<!-- guides-nav -->
> **Guides:** [Home](../README.md) · [Get the files](GET_THE_FILES.md) · **Getting started (Mac)** · [Windows: Command Prompt](WINDOWS_CMD.md) · [Windows: PowerShell](WINDOWS_POWERSHELL.md) · [Quick answers](QUICK_REFERENCE.md) · [Operator guide](OPERATOR_GUIDE.md) · [First deploy](FIRST_DEPLOY.md) · [Developer guide](DEVELOPER_GUIDE.md) · [Claude skills](../claude/capabilities/README.md)
<!-- /guides-nav -->

Follow this from top to bottom the first time. Already running? Use the [quick reference](QUICK_REFERENCE.md).

Commands are for a Mac, run in Terminal from the project folder (`cd ~/MinecraftServerAWS`). Replace words in CAPITALS.
Don't have the project folder yet? See [Getting the files](GET_THE_FILES.md).
(On Windows, follow [WINDOWS_POWERSHELL.md](WINDOWS_POWERSHELL.md) or [WINDOWS_CMD.md](WINDOWS_CMD.md) instead. The Windows script has not been tested on a real Windows PC yet.)

> Starting, joining and stopping (with its final backup) have been tested on AWS. Restoring a backup hasn't been tested yet, so run `mc world save` before anything you'd hate to lose.

## Part 1: Set it up (owner, once)

**1. Start Docker and sign in to AWS.**
```
colima start
aws login
aws sts get-caller-identity
```
The last command should show your account number.

**2. Enter your settings.** Put personal details in `src/CDK/config/server.local.yaml`, which is never uploaded to GitHub:
```yaml
players: [YOURNAME]
ops: [YOURNAME]
alerts:
  email: YOU@EXAMPLE.COM
```
Other settings (size, message, difficulty, view distance) are in `src/CDK/config/server.yaml`.

**3. Prepare the account.** Only needed once:
```
cd src/CDK
npm ci
npx cdk bootstrap aws://ACCOUNT_NUMBER/us-east-1
```

**4. Deploy.** Charges begin here. Read the permissions it lists, then type `y`.
```
npx cdk deploy
cd ../..
```

**5. Turn on alerts.**
- Click the confirmation link in the email from AWS.
- In the AWS console: Billing and Cost Management, Billing preferences, turn on "Receive CloudWatch billing alerts".

**6. Connect the commands to your server.**
```
scripts/mc setup              # finds your server (if it lists several: scripts/mc setup <name>)
scripts/mc status
```
You should see `Server: STOPPED`.

## Part 2: Play for the first time

**7. Allow your home internet address.** Nobody can connect until you do. Search the web for "what is my IP" and use the one that looks like `1.2.3.4`.
```
scripts/mc ips add 1.2.3.4 YOURNAME
scripts/mc ips
```

**8. Choose your world (optional).** Skip this for a survival world with a random seed.
```
scripts/mc world new castle --creative --seed 12345
```
Use `--survival` instead of `--creative` if you prefer, and leave out `--seed 12345` for a random one.

**9. Start the server** and wait for `Ready!`. This should take several minutes.
```
scripts/mc start
```

**10. Join.** In Minecraft Java Edition, on the version shown by `scripts/mc status`: Multiplayer, Add Server, and paste the address from:
```
scripts/mc address
```

**11. Stop when you're done.** This kicks everyone, saves and backs up.
```
scripts/mc stop
```
There is no schedule, so **the server runs, and costs money, until you stop it.** You get a reminder email after about 8 hours.

## Part 3: Invite friends

**12. Get two things from each friend:** their Minecraft Java username, and their address from "what is my IP" at home.

**13. Add both.** This works while the server is on; wait about a minute.
```
scripts/mc players add FRIEND
scripts/mc ips add 1.2.3.4 FRIEND
```

**14. Send them** the address from `scripts/mc address`.

**15. If they can't join,** run `scripts/mc connections`:

| You see | Do this |
|---|---|
| REFUSED: not on the player list | Check the spelling, then `scripts/mc players add FRIEND` |
| FAILED | Have them restart Minecraft and sign in again |
| Nothing | Their address isn't allowed or has changed (`scripts/mc ips`), or they typed the wrong server address |

**16. To remove someone,** do both:
```
scripts/mc players remove FRIEND
scripts/mc ips remove FRIEND
```

## Part 4: Everyday use

| I want to... | Type |
|---|---|
| Check on it | `scripts/mc status` |
| Start / stop | `scripts/mc start` / `scripts/mc stop` |
| Make a backup that's kept forever | `scripts/mc world save LABEL` |
| See my worlds | `scripts/mc world list` |
| Switch worlds or go back to an earlier save | `scripts/mc stop`, then `scripts/mc world select`, then `scripts/mc start` |
| Make a new world | `scripts/mc stop`, then `scripts/mc world new NAME`, then `scripts/mc start` |
| Update Minecraft (backs up first) | `scripts/mc start --update` while it's stopped |

**Updates:** automatic updates run only before scheduled sessions. With no schedule, Minecraft updates only when you use `--update`.

## Part 5: Add a schedule later (optional)

```
scripts/mc schedule edit
```
Replace `weekly: {}` with, for example:
```yaml
weekly:
  friday: ["19:00-23:00"]
```
Times are US Eastern. Save and close; it's checked before it takes effect. To go back to no schedule, change it to `weekly: {}`.

## Part 6: If something goes wrong

1. `scripts/mc status`
2. `scripts/mc logs restore`, `scripts/mc logs minecraft` or `scripts/mc logs backup` (Ctrl-C to quit)
3. Not signed in? `aws login`
4. Worried about cost? `scripts/mc stop`
