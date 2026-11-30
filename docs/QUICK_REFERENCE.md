# Minecraft server: quick answers

<!-- guides-nav -->
> **Guides:** [Home](../README.md) · [Get the files](GET_THE_FILES.md) · [Getting started (Mac)](GETTING_STARTED.md) · [Windows: Command Prompt](WINDOWS_CMD.md) · [Windows: PowerShell](WINDOWS_POWERSHELL.md) · **Quick answers** · [Operator guide](OPERATOR_GUIDE.md) · [First deploy](FIRST_DEPLOY.md) · [Developer guide](DEVELOPER_GUIDE.md) · [Claude skills](../claude/capabilities/README.md)
<!-- /guides-nav -->

Find your question, click it to open the answer. Type the commands exactly as shown, replacing the parts in CAPITALS.
(On a Mac, run them from the project folder as `scripts/mc ...`. On Windows, run them from the `scripts` folder: see the [Command Prompt](WINDOWS_CMD.md) or [PowerShell](WINDOWS_POWERSHELL.md) guide. No project folder yet? See [Getting the files](GET_THE_FILES.md).)

<details>
<summary><b>Turning the server on and off</b></summary>
<blockquote>

<details><summary>Is the server on right now?</summary>

`mc status`
</details>

<details><summary>How do I turn it on?</summary>

`mc start`, then wait for "Ready!". Expect several minutes.

- <details><summary>Do I have to turn it on for scheduled sessions?</summary>

  No, but there is no schedule unless you add one (`mc schedule edit`).
  </details>
- <details><summary>Will it turn itself off?</summary>

  Only at the next scheduled closing time. Otherwise it stays on, and costs money, until you run `mc stop`.
  </details>
</details>

<details><summary>How do I turn it off?</summary>

`mc stop`. Everyone is disconnected and the world is saved first.
</details>

<details><summary>What address do players type in?</summary>

`mc address`. It never changes.
</details>

<details><summary>How do I change the play times?</summary>

`mc schedule edit`. It won't save if there is a mistake, and tells you what to fix.

- <details><summary>How do I write a time?</summary>

  24-hour US Eastern time, in quotes: `friday: ["19:00-23:00"]` is Friday 7pm to 11pm.
  </details>
- <details><summary>How do I cancel one day?</summary>

  Add the date under `skip:`, like `- 2026-12-25`.
  </details>
</details>
</blockquote>
</details>

<details>
<summary><b>Who can join</b></summary>
<blockquote>

<details><summary>How do I let someone in?</summary>

1. `mc players add USERNAME` (their Minecraft Java username)
2. `mc ips add 1.2.3.4 USERNAME` (their internet address)

- <details><summary>They still can't join. Why?</summary>

  1. `mc status`: is the server on?
  2. `mc connections`: do you see their attempt?
     - "REFUSED: not on the player list": check the spelling of the name, then add it.
     - "FAILED": they may need to sign in to Minecraft again, or someone else is using that name.
     - Nothing listed: check the address, and check `mc ips` in case IP filtering is blocking them.
  </details>
</details>

<details><summary>How do I remove someone?</summary>

`mc players remove USERNAME`
</details>

<details><summary>How do I see who tried to connect, and from where?</summary>

`mc connections` shows the last 24 hours. `mc connections 72` shows three days (30 days at most).

- <details><summary>What do the results mean?</summary>

  - **JOINED**: they got in.
  - **REFUSED: not on the player list**: a real Minecraft account you haven't allowed.
  - **FAILED**: they never finished signing in. The name could be fake. Scanning bots look like this.
  </details>
- <details><summary>Why is an attempt missing?</summary>

  New attempts can take a minute to show up. If IP filtering is on, blocked addresses never reach the server, so there is nothing to show.
  </details>
</details>

<details><summary>Is the server limited to certain IP addresses?</summary>

Yes. Only addresses you allow can reach the server, and a new server starts with none allowed. `mc ips` shows the list.

- <details><summary>How do I allow a player's address?</summary>

  Ask them to search the web for "what is my IP" at home (they need the one like 1.2.3.4), then `mc ips add 1.2.3.4 USERNAME`.
  </details>
- <details><summary>They can't find their address</summary>

  With the server on and the player on the player list: `mc ips off`, have them join, wait a minute, `mc ips add USERNAME`, wait a few seconds, `mc ips on`.
  </details>
- <details><summary>Someone suddenly can't connect</summary>

  Their home address probably changed. Ask them to search the web for "what is my IP" (they need the one like 1.2.3.4), then `mc ips add 1.2.3.4 USERNAME`. To let everyone reach the server again: `mc ips off`.
  </details>
- <details><summary>Does this replace the player list?</summary>

  No. Both have to allow a person.
  </details>
</details>

<details><summary>How do I make someone an admin?</summary>

`mc players op USERNAME`. To undo it: `mc players deop USERNAME`
</details>
</blockquote>
</details>

<details>
<summary><b>Worlds</b> (stop the server first: <code>mc stop</code>)</summary>
<blockquote>

<details><summary>What worlds do I have?</summary>

`mc world list`
</details>

<details><summary>How do I switch worlds, or go back to an earlier save?</summary>

`mc world select`, pick a world by number, pick a save by number (or press Enter to continue where you left off), then `mc start`.

- <details><summary>Will I lose my current world?</summary>

  No. Other worlds and saves stay in storage. Going back to an earlier save does leave behind what you did after it.
  </details>
- <details><summary>Why are updates paused afterwards?</summary>

  So an old world isn't upgraded by surprise. When you want updates again: `mc version hold off`
  </details>
</details>

<details><summary>How do I make a new world?</summary>

`mc world new NAME`, then `mc start`. The name uses lowercase letters, numbers and dashes.

- <details><summary>Creative instead of survival?</summary>

  `mc world new NAME --creative` (survival is the normal choice)
  </details>
- <details><summary>With a certain seed?</summary>

  `mc world new NAME --seed 12345`. Combine them: `mc world new NAME --creative --seed "my seed"`
  </details>
- <details><summary>What seed does my world have?</summary>

  `mc world list`. Random seeds appear after the first backup.
  </details>
- <details><summary>On an older Minecraft version?</summary>

  `mc world new NAME --version 26.2`
  </details>
</details>

<details><summary>How do I delete a world?</summary>

`mc world delete WORLD`. It asks you to type the name. Its newest backup is kept for 30 days.
</details>
</blockquote>
</details>

<details>
<summary><b>Backups and updates</b></summary>
<blockquote>

<details><summary>Is my world backed up?</summary>

Yes: every 15 minutes while people play, and each time the server stops. See them with `mc backups`.

- <details><summary>Can I make a backup that is kept forever?</summary>

  `mc world save LABEL`
  </details>
</details>

<details><summary>What happens when Minecraft updates?</summary>

With a schedule, the server backs up the world and updates itself before the next session. Without one, run `mc start --update` while it is stopped.

- <details><summary>How do I stop it from updating?</summary>

  `mc version hold on`. To resume: `mc version hold off`
  </details>
- <details><summary>Can I undo an update?</summary>

  Yes: `mc stop`, `mc world select`, choose the "pre-update" save, `mc start`.
  </details>
</details>
</blockquote>
</details>

<details>
<summary><b>Problems and costs</b></summary>
<blockquote>

<details><summary>It says I'm not signed in to AWS</summary>

`aws login`
</details>

<details><summary>It's laggy</summary>

Ask the owner about a bigger server size.
</details>

<details><summary>What does it cost?</summary>

About $6 a month for around 20 hours of play (an estimate). Actual spending is on the "Costs" dashboard.
</details>

<details><summary>Something else is wrong</summary>

Run `mc status`, then send what it says to the owner. More detail: [operator guide](OPERATOR_GUIDE.md).
</details>
</blockquote>
</details>
