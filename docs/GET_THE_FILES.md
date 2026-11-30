# Getting the files onto your computer

<!-- guides-nav -->
> **Guides:** [Home](../README.md) · **Get the files** · [Getting started (Mac)](GETTING_STARTED.md) · [Windows: Command Prompt](WINDOWS_CMD.md) · [Windows: PowerShell](WINDOWS_POWERSHELL.md) · [Quick answers](QUICK_REFERENCE.md) · [Operator guide](OPERATOR_GUIDE.md) · [First deploy](FIRST_DEPLOY.md) · [Developer guide](DEVELOPER_GUIDE.md) · [Claude skills](../claude/capabilities/README.md)
<!-- /guides-nav -->

The server is controlled by a small set of files (the "server tools"). You need a copy of them on your computer once. Pick **one** option:

| Option | Good for | Getting updates later |
|---|---|---|
| **[1. Download them](#option-1-download-the-files)** | Most people. Nothing to install. | Download again |
| **[2. Use Git](#option-2-use-git-and-git-bash-windows)** | If you'll update often, or already use Git | One command |

Either way, the files end up in a folder called **`MinecraftServerAWS`** in your **home folder**:
- Windows: `C:\Users\YOURNAME\MinecraftServerAWS`
- Mac: `/Users/YOURNAME/MinecraftServerAWS`

The other guides expect it there.

> **Private project?** If the GitHub page says **404** or "Page not found", the project isn't public. Ask the owner to add your GitHub account, sign in to GitHub, and try again.

---

## Option 1: Download the files

### Windows

1. Open this page in your browser: **https://github.com/seansnively/MinecraftServerAWS**
2. Click the green **Code** button, then **Download ZIP**. A file called `MinecraftServerAWS-main.zip` is saved to your **Downloads** folder.
3. Open your **Downloads** folder, **right-click** `MinecraftServerAWS-main.zip` and click **Extract All...**
4. In the box that opens, replace the folder path with your home folder. Type `C:\Users\` followed by your Windows user name, for example `C:\Users\Sam`. Not sure of your user name? Open File Explorer and click **This PC → Local Disk (C:) → Users**: it's the folder with your name.
5. Click **Extract**.
6. In your home folder you now have a folder called **`MinecraftServerAWS-main`**. **Right-click** it, click **Rename**, and change the name to **`MinecraftServerAWS`**.

**Done.** Go back to your guide: [Command Prompt](WINDOWS_CMD.md) or [PowerShell](WINDOWS_POWERSHELL.md).

> **Shortcut (copy-paste, only works once the project is public):** paste this into Command Prompt instead of steps 1-6.
> ```
> cd %USERPROFILE%
> curl -L -o mc.zip https://github.com/seansnively/MinecraftServerAWS/archive/refs/heads/main.zip
> tar -xf mc.zip
> ren MinecraftServerAWS-main MinecraftServerAWS
> del mc.zip
> ```

### Mac

1. Open **https://github.com/seansnively/MinecraftServerAWS** in Safari or Chrome.
2. Click the green **Code** button, then **Download ZIP**. Your Mac unzips it in **Downloads** as a folder called **`MinecraftServerAWS-main`**.
3. Rename that folder to **`MinecraftServerAWS`** (click it, press **Return**, type the new name, press **Return**).
4. Drag it onto your home folder (in Finder: **Go → Home**).

**Done.** Go back to [Getting started](GETTING_STARTED.md).

### Getting updates (download option)

When the owner says the tools changed:
1. Delete your `MinecraftServerAWS` folder. Nothing important is in it: worlds, players and settings all live in AWS.
2. Do Option 1 again.

---

## Option 2: Use Git and Git Bash (Windows)

Git is a free tool for copying projects like this one and keeping them up to date. **Git Bash** comes with it: a window for typing commands, like Command Prompt.

### Install Git (once)

1. Open **https://git-scm.com/downloads/win** and click the link to download the latest **x64** version of Git for Windows.
2. Open the downloaded file (`Git-...-64-bit.exe`). Click **Yes** if Windows asks to allow changes.
3. Click **Next** on every screen without changing anything, then **Install**, then **Finish**.

Or, if you already have a Command Prompt open, paste this instead:
```
winget install --id Git.Git -e --accept-source-agreements --accept-package-agreements
```

### Copy the files (once)

1. Click **Start**, type **Git Bash**, and open it. A black window opens.
2. Paste this (in Git Bash, paste with **right-click → Paste** or **Shift+Insert**) and press **Enter**:
   ```
   cd ~
   git clone https://github.com/seansnively/MinecraftServerAWS.git
   ```
3. If a GitHub sign-in window pops up, sign in with your GitHub account.

You now have `C:\Users\YOURNAME\MinecraftServerAWS`. **Done.** Go back to your guide: [Command Prompt](WINDOWS_CMD.md) or [PowerShell](WINDOWS_POWERSHELL.md).

### Getting updates (Git option)

Open Git Bash and paste:
```
cd ~/MinecraftServerAWS
git pull
```

### Can I run the server commands in Git Bash?

Probably, with the Mac-style commands (`scripts/mc status` from the `MinecraftServerAWS` folder, after installing the AWS CLI). But this **hasn't been tested on Windows**. Use the [Command Prompt](WINDOWS_CMD.md) or [PowerShell](WINDOWS_POWERSHELL.md) guide for the server commands, and Git Bash only to get and update the files.

### Mac

Macs can use Git too. Open **Terminal** and paste:
```
cd ~
git clone https://github.com/seansnively/MinecraftServerAWS.git
```
If your Mac asks to install "command line developer tools", click **Install**, wait for it to finish, and paste the two lines again. Update later with `cd ~/MinecraftServerAWS` and `git pull`.
