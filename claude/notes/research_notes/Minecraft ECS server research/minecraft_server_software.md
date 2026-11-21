# Minecraft Server Software Layer (itzg/minecraft-server, versions, allow list, auth, RCON)

Research date: 2026-11-21. Sources were the itzg docs on readthedocs, the itzg source repos (shallow clones of docker-minecraft-server at commit 0699bd8, 2026-11-21; docker-mc-backup; mc-image-helper), minecraft.wiki, and live Mojang endpoints. Facts marked "(source code)" were read from the repo files linked.

Current state at research time: the latest Minecraft release is **26.3** and the latest snapshot is **26.4-snapshot-10**, per the live manifest. The 26.3 server needs **Java 25**. The latest itzg image release is **2026.11.0**, published 2026-11-09.

## 1. itzg/minecraft-server: env vars and semantics

### Takeaway
Use `EULA=TRUE`, `TYPE=VANILLA` (the default) and an explicit `VERSION`. With `VERSION=LATEST` (the default) or `SNAPSHOT`, the image re-resolves the version against Mojang's manifest on every container start, and it downloads and uses a newer jar automatically. That can upgrade the world without warning, so pin `VERSION` and treat upgrades as a deliberate step. The image writes the RCON password to `/data/.rcon-cli.env` and `/data/.rcon-cli.yaml`, and it sends a graceful `stop` over RCON on SIGTERM. You can tune memory with `MEMORY`, `INIT_MEMORY` and `MAX_MEMORY` (percentages are allowed), and turn on Aikar flags with `USE_AIKAR_FLAGS=true`.

### Cited Findings
**EULA, TYPE, VERSION**
- The Dockerfile sets `ENV TYPE=VANILLA VERSION=LATEST EULA="" UID=1000 GID=1000`. A comment there says "End user MUST set EULA and change RCON_PASSWORD". — [Dockerfile](https://github.com/itzg/docker-minecraft-server/blob/master/Dockerfile)
- If `/data/eula.txt` does not exist and `EULA` is not true, startup logs an error asking you to accept the EULA with `-e EULA=TRUE`, then exits. (source code) — [scripts/start-configuration](https://github.com/itzg/docker-minecraft-server/blob/master/scripts/start-configuration)
- `VERSION` is case sensitive. The default is `LATEST` (latest release) and `SNAPSHOT` means the latest snapshot. Specific legacy versions such as `1.21.11-rc1` and new-scheme versions such as `26.1`, `26.1-snapshot-1`, `26.1-pre-1` and `26.1-rc-1` are also accepted. — [Minecraft versions doc](https://docker-minecraft-server.readthedocs.io/en/latest/versions/minecraft/)
- With LATEST or SNAPSHOT, "an upgrade can be performed by simply restarting the container". On startup, if the channel has a newer version, the new server jar is downloaded and used. Old jars may remain in /data and are safe to delete. The page gives no warning about world upgrades or downgrades. — [Minecraft versions doc](https://docker-minecraft-server.readthedocs.io/en/latest/versions/minecraft/)
- Vanilla install runs `mc-image-helper install-vanilla --output-directory=/data --version="${VERSION}"` on every start. `FORCE_REDOWNLOAD=true` adds `--force-reinstall`. (source code) — [scripts/start-deployVanilla](https://github.com/itzg/docker-minecraft-server/blob/master/scripts/start-deployVanilla)
- mc-image-helper resolves versions from `https://launchermeta.mojang.com/mc/game/version_manifest_v2.json`. This is the legacy hostname for the same manifest that piston-meta serves. (source code) — [MinecraftVersionsApi.java](https://github.com/itzg/mc-image-helper/blob/master/src/main/java/me/itzg/helpers/versions/MinecraftVersionsApi.java)

**Memory / JVM**
- `MEMORY` defaults to `1G` and sets both Xms and Xmx. `INIT_MEMORY` and `MAX_MEMORY` override each one independently, using the format `<size>[g|G|m|M|k|K]`. A `<size>%` value maps to `-XX:InitialRAMPercentage` / `-XX:MaxRAMPercentage`. — [JVM options doc](https://docker-minecraft-server.readthedocs.io/en/latest/configuration/jvm-options/)
- Setting `MEMORY=""` lets the JVM size the heap from the container limit, which defaults to 25% of the limit. These settings cover only the heap, so the container limit needs headroom; the docs cite roughly 25% extra as a best practice. — [JVM options doc](https://docker-minecraft-server.readthedocs.io/en/latest/configuration/jvm-options/)
- `JVM_OPTS` takes general options. `JVM_XX_OPTS` takes `-XX` options, space-delimited. `JVM_DD_OPTS` takes comma-separated `name=value` pairs for `-D` properties. — [JVM options doc](https://docker-minecraft-server.readthedocs.io/en/latest/configuration/jvm-options/)
- `USE_AIKAR_FLAGS=true` applies Aikar's G1 flags (from mcflags.emc.gs). When MAX_MEMORY is 12g or more, the variant switches to G1NewSizePercent=40, G1HeapRegionSize=16M and so on. Below 12g it uses G1NewSizePercent=30, G1HeapRegionSize=8M, G1ReservePercent=20 and InitiatingHeapOccupancyPercent=15. The alternatives are `USE_MEOWICE_FLAGS` and `USE_MEOWICE_ZGC_FLAGS` (the ZGC variant is for 32GB or more). (source code + doc) — [scripts/start-finalExec-jvmFlags](https://github.com/itzg/docker-minecraft-server/blob/master/scripts/start-finalExec-jvmFlags), [JVM options doc](https://docker-minecraft-server.readthedocs.io/en/latest/configuration/jvm-options/)

**Server properties**
- `OVERRIDE_SERVER_PROPERTIES` defaults to `true`, so the image re-applies env-mapped properties to server.properties on each start. `SKIP_SERVER_PROPERTIES=true` stops the image from touching the file. (source code) — [scripts/start-setupServerProperties](https://github.com/itzg/docker-minecraft-server/blob/master/scripts/start-setupServerProperties)
- `DIFFICULTY` defaults to `easy`; valid values are peaceful, easy, normal and hard. If `MOTD` is unset, the image computes one, and it supports `§` codes and `\n`. `LEVEL` (the world save name) defaults to `world`. `ONLINE_MODE` maps to `online-mode` and `MAX_PLAYERS` maps to `max-players`. — [Server properties doc](https://docker-minecraft-server.readthedocs.io/en/latest/configuration/server-properties/)
- Vanilla defaults: `online-mode=true`, `max-players=20`, `motd="A Minecraft Server"`, `difficulty=easy`, `level-name=world`. `pause-when-empty-seconds=60`, where a negative value means never pause. — [minecraft.wiki server.properties](https://minecraft.wiki/w/Server.properties)

**RCON**
- RCON is on by default in the image. `ENABLE_RCON=false` disables it, which also removes the interactive and color console. `RCON_PORT` defaults to 25575; change it only with good reason, and never through `rcon.port` in server.properties. — [Server properties doc](https://docker-minecraft-server.readthedocs.io/en/latest/configuration/server-properties/)
- Password handling (source code): `RCON_PASSWORD_FILE` is read if it is set, and is recommended for Docker secrets. Otherwise, if `RCON_PASSWORD` is unset, startup generates one with `openssl rand -hex 12`, which gives a new random value on every start. It then writes `password=<pw>` to `$HOME/.rcon-cli.env` and `password: "<pw>"` to `$HOME/.rcon-cli.yaml`, where `HOME=/data`. Both files are removed when RCON is disabled. — [scripts/start-configuration](https://github.com/itzg/docker-minecraft-server/blob/master/scripts/start-configuration)
- The built-in CLI is `docker exec -i mc rcon-cli` for interactive use, or `docker exec mc rcon-cli <command>` for one command. When RCON is off, `CREATE_CONSOLE_IN_PIPE=true` plus `mc-send-to-console` is the fallback. — [Sending commands doc](https://docker-minecraft-server.readthedocs.io/en/latest/sending-commands/commands/)
- Hooks for running RCON commands at lifecycle points: `RCON_CMDS_STARTUP`, `RCON_CMDS_ON_CONNECT`, `RCON_CMDS_ON_DISCONNECT`, `RCON_CMDS_FIRST_CONNECT` and `RCON_CMDS_LAST_DISCONNECT`, with `RCON_CMDS_PERIOD` defaulting to 10s. (source code) — [scripts/start-rconcmds](https://github.com/itzg/docker-minecraft-server/blob/master/scripts/start-rconcmds)
- Vanilla's own default is `enable-rcon=false`. With a blank `rcon.password`, RCON "will not start as a safeguard". `broadcast-rcon-to-ops` defaults to true. — [minecraft.wiki server.properties](https://minecraft.wiki/w/Server.properties)

**Shutdown**
- The Dockerfile declares `STOPSIGNAL SIGTERM`. — [Dockerfile](https://github.com/itzg/docker-minecraft-server/blob/master/Dockerfile)
- On a stop signal, "the Minecraft process wrapper will attempt to send a "stop" command via RCON or console". `STOP_DURATION` (default 60s) is how long the wrapper waits for a graceful stop. `STOP_SERVER_ANNOUNCE_DELAY` sets the seconds to wait after a shutdown announcement, and `STOP_SERVER_DELAY_COMMAND` can replace the announcement. Sending SIGUSR1 skips the delay. The orchestrator's stop grace period must be longer than the announce delay plus the save time, and exit code 137 means the grace period was too short. — [Misc options doc](https://docker-minecraft-server.readthedocs.io/en/latest/configuration/misc-options/)
- `SETUP_ONLY=true` prepares the files and exits without starting the server. The server runs as UID/GID 1000 by default. — [Misc options doc](https://docker-minecraft-server.readthedocs.io/en/latest/configuration/misc-options/)

**Autopause / autostop**
- `ENABLE_AUTOSTOP=TRUE` stops the container when idle. The docs name "saving billing on AWS Fargate" as a use case. Settings: `AUTOSTOP_TIMEOUT_EST=3600` (seconds after the last disconnect), `AUTOSTOP_TIMEOUT_INIT=1800` (seconds after start with no connection), `AUTOSTOP_PERIOD=10`. The restart policy must be "no". A `/data/.skip-stop` file blocks the stop and resets the timer. Autostop is incompatible with autopause. — [Autostop doc](https://docker-minecraft-server.readthedocs.io/en/latest/misc/autopause-autostop/autostop/)
- `ENABLE_AUTOPAUSE` freezes the JVM when idle and wakes it with knockd. The docs advise against it as of 1.21.2 because vanilla now pauses natively (`PAUSE_WHEN_EMPTY_SECONDS`). It needs `MAX_TICK_TIME=-1`, and rootless setups may need CAP_NET_RAW. Defaults are TIMEOUT_INIT=600, TIMEOUT_EST=3600, TIMEOUT_KN=120 and interface eth0. A `.paused` file is written to /data while paused. — [Autopause doc](https://docker-minecraft-server.readthedocs.io/en/latest/misc/autopause-autostop/autopause/)

**Healthcheck, /data, arch**
- The built-in healthcheck is `HEALTHCHECK --start-period=2m --retries=2 --interval=30s CMD mc-health`. — [Dockerfile](https://github.com/itzg/docker-minecraft-server/blob/master/Dockerfile)
- `mc-health` wraps `mc-monitor status` with the right arguments. `DISABLE_HEALTHCHECK=true` is available. Example compose config: `test: mc-health, start_period: 1m, interval: 5s, retries: 20`. — [Healthcheck doc](https://docker-minecraft-server.readthedocs.io/en/latest/misc/healthcheck/)
- `/data` is the declared VOLUME and WORKDIR, and everything the container manages lives there. Without a mount it becomes an anonymous volume that is lost when the container is removed. — [Data directory doc](https://docker-minecraft-server.readthedocs.io/en/latest/data-directory/)
- Files under /data include `server.properties`, `eula.txt`, `whitelist.json`, `ops.json`, `.rcon-cli.env`/`.yaml`, `.install-vanilla.env`, the server jar, and the world folder `/data/<LEVEL>` (default `/data/world`). (source code / docs above)
- Vanilla 26.x world layout: `world/level.dat`, `session.lock`, `data/`, `datapacks/`, `players/{data,stats,advancements}` (formerly playerdata/stats/advancements), and `dimensions/minecraft/{overworld,the_nether,the_end}/{region,entities,poi}`. The old `DIM-1`/`DIM1` folders were renamed in 26.1 Snapshot 6. — [minecraft.wiki Java Edition level format](https://minecraft.wiki/w/Java_Edition_level_format)
- Architectures: `latest`, `stable` and `java25` are Java 25 Ubuntu Hotspot images for amd64, arm64 and riscv64. `java25-alpine`, `java25-jdk` and `java25-graalvm` cover amd64 and arm64. `java21*` covers amd64 and arm64. armv7 is only available for java17 and older. — [Java versions doc](https://docker-minecraft-server.readthedocs.io/en/latest/versions/java/)

### Inferences
- For an unattended ECS task, `VERSION=LATEST` means any task restart, including an autostop/restart cycle or a Fargate host replacement, can silently upgrade the world, which is one-way. Pin `VERSION=26.3` (or whatever is current), have the Java version checker raise a notification or PR, and take a backup before changing VERSION.
- Use `RCON_PASSWORD_FILE` or an env var injected from Secrets Manager / SSM, so the password is stable and known to the backup sidecar or Java client. The default random password changes every start, and only processes that can read `/data/.rcon-cli.env` can recover it.
- A sidecar in the same task that mounts the same `/data` EFS volume could read `/data/.rcon-cli.env`, but an explicit secret is cleaner.
- Set the ECS `stopTimeout` (Fargate maximum is 120s) above `STOP_SERVER_ANNOUNCE_DELAY` plus save time, and keep it at or near `STOP_DURATION`.
- Vanilla's built-in `pause-when-empty-seconds` already cuts CPU use when nobody is online. `ENABLE_AUTOSTOP` is the feature that saves Fargate cost.

### Gaps
- I did not verify the exact exit code autostop produces, or whether mc-health reports healthy while the server is natively paused.

## 2. Image tags and pinning

### Takeaway
`latest` and `stable` both point to Java 25 and move over time. Dated release tags such as `2026.11.0-java25` pin an exact image build. In production, pin a dated release tag (or a digest) and pair it with a pinned `VERSION`. Upgrade both deliberately, for example with Renovate.

### Cited Findings
- "Since the tags referenced above will shift as the newest image build brings in new features and bug fixes, released variants of those can also be used to pin a specific build of the image." Syntax: `itzg/minecraft-server:<release>-<java tag>`, for example `2024.4.0-java17`. — [Java versions doc](https://docker-minecraft-server.readthedocs.io/en/latest/versions/java/)
- "The `stable` image tag ... shifts to refer to the most recently released version", with per-variant `stable-{variant}` tags. — [Java versions doc](https://docker-minecraft-server.readthedocs.io/en/latest/versions/java/)
- Recent releases: 2026.11.0 (2026-11-09), 2026.10.1 (2026-10-25), 2026.10.0 (2026-10-10). — [GitHub releases](https://github.com/itzg/docker-minecraft-server/releases)
- The docs' own compose example uses `image: itzg/minecraft-server:latest` with `pull_policy: daily`. — [Data directory doc](https://docker-minecraft-server.readthedocs.io/en/latest/data-directory/)
- The 26.3 server's `version.json` declares `"java_version": 25` and `"world_version": 5023`. The manifest's per-version JSON has `javaVersion.majorVersion: 25`. (Verified by downloading server.jar sha1 33680f5f…) — [26.3 version JSON](https://piston-meta.mojang.com/v1/packages/ead839cbccf0ddf013c3f935f2840080b5cb0d26/26.3.json)

### Inferences
- A suggested tag is `itzg/minecraft-server:2026.11.0-java25`, or `stable-java25` if you accept image drift but want released builds only. The upstream docs show `latest` for convenience, but they explicitly provide release tags for pinning.
- Minecraft 26.x needs Java 25, so java21 tags will not run current versions.

### Gaps
- The docs give no explicit "you should pin in production" statement. The pinning recommendation is inferred from the documented semantics.

## 3. Allow list (whitelist): image handling and live updates

### Takeaway
Setting `WHITELIST` (usernames or UUIDs) turns on both `white-list` and `enforce-whitelist`. By default (`EXISTING_WHITELIST_FILE=SYNC_FILE_MERGE_LIST`), the list is merged into the existing `whitelist.json` on each start, so entries are added but not removed. Use `SYNCHRONIZE` to make the env var the source of truth. At runtime, `whitelist add <name>` and `whitelist remove <name>` over RCON take effect immediately and persist to whitelist.json. `whitelist reload` re-reads a file edited on disk. With enforce on, players who are no longer listed get kicked after a reload.

### Cited Findings
- `WHITELIST` takes usernames and/or UUIDs, separated by commas or newlines. `WHITELIST_FILE` takes a URL or path. `EXISTING_WHITELIST_FILE` options: `SKIP` (legacy OVERRIDE_WHITELIST=false), `SYNCHRONIZE` (legacy OVERRIDE_WHITELIST=true; WHITELIST wins over WHITELIST_FILE), `MERGE`, and `SYNC_FILE_MERGE_LIST` (default). Use Java profile names, not Xbox gamertags. — [Server properties doc](https://docker-minecraft-server.readthedocs.io/en/latest/configuration/server-properties/)
- In code, when `WHITELIST` is set and the mode is the default `SYNC_FILE_MERGE_LIST`, the mode is normalized to `MERGE`. `APPEND_WHITELIST=true` forces MERGE and `OVERRIDE_WHITELIST=true` forces SYNCHRONIZE. (source code) — [scripts/start-setupRbac](https://github.com/itzg/docker-minecraft-server/blob/master/scripts/start-setupRbac)
- If `WHITELIST`, `WHITELIST_FILE` or `ENABLE_WHITELIST=true` is set, the script sets `WHITELIST_PROP=true` and `ENFORCE_WHITELIST=true`. On first setup, or with ENABLE_WHITELIST=false, it disables the whitelist. (source code) — [scripts/start-setupServerProperties](https://github.com/itzg/docker-minecraft-server/blob/master/scripts/start-setupServerProperties)
- `OPS` and `EXISTING_OPS_FILE` behave the same way. SYNCHRONIZE keeps `level` and `bypassesPlayerLimit`. — [Server properties doc](https://docker-minecraft-server.readthedocs.io/en/latest/configuration/server-properties/)
- Vanilla commands: `whitelist add|remove <targets>` ("The player does not need to be online"), `list`, `on`, `off`, and `reload` ("for cases where the file was edited outside the game"). Permission level 3. Ops can always connect while the whitelist is on. — [minecraft.wiki /whitelist](https://minecraft.wiki/w/Commands/whitelist)
- With `enforce-whitelist` (vanilla default false), "players not present on the whitelist get kicked from the server after the server reloads the whitelist file". Vanilla's `white-list` default changed to `true` in 26.3 snapshot 2. "Ops are automatically whitelisted". — [minecraft.wiki server.properties](https://minecraft.wiki/w/Server.properties)
- Response strings from the 26.3 server jar's en_us.json: `Added %s to the whitelist`, `Player is already whitelisted`, `Removed %s from the whitelist`, `Player is not whitelisted`, `Reloaded the whitelist`, `There are %s whitelisted player(s): %s`, `There are no whitelisted players`. The Java command is still `whitelist` (Bedrock uses `allowlist`). (extracted from server.jar 26.3) — [26.3 server.jar](https://piston-data.mojang.com/v1/objects/33680f5f2ac32864d6d7cf5e56a705fdb3e05f4c/server.jar)

### Inferences
- Recommended flow: the Java control plane sends `whitelist add <name>` over RCON and parses for "Added … to the whitelist" or "Player is already whitelisted". It also stores the canonical list (for example in DynamoDB or SSM) and passes it as `WHITELIST` with `EXISTING_WHITELIST_FILE=SYNCHRONIZE`, so restarts converge to the stored list. Using the default MERGE mode means removals made only in env vars never take effect.
- Removing a player while the server is running, with enforce on, should kick them right away. This is inferred from the enforce-whitelist semantics; the vanilla remove command applies the change in-process.

### Gaps
- I did not confirm from source whether `whitelist remove` kicks online players immediately without a `reload` when enforce is on. The wiki ties the kick to a reload.

## 4. Online-mode authentication and username to UUID resolution

### Takeaway
The operator does not need a Minecraft or Microsoft account or any credentials to run a vanilla server in online mode. The server only calls Mojang's public `hasJoined` session endpoint for each connecting player, using a per-start RSA keypair. Each player needs a Java Edition account. The image resolves whitelist and ops usernames to UUIDs through PlayerDB by default, or through the Mojang API with `USER_API_PROVIDER=mojang`. Both lookups are unauthenticated calls made at container start.

### Cited Findings
- The server uses its own 1024-bit RSA keypair generated at startup. It verifies a player by calling `https://sessionserver.mojang.com/session/minecraft/hasJoined?username=…&serverId=<hash>[&ip=…]`, which returns `id`, `name` and `properties` (skin textures). The client side calls `/session/minecraft/join` with its own access token. — [minecraft.wiki Protocol Encryption](https://minecraft.wiki/w/Java_Edition_protocol/Encryption)
- `online-mode=true` checks every connecting player against the Minecraft account database. If minecraft.net is unreachable, "no players can connect". `false` is meant for servers not connected to the internet. — [minecraft.wiki server.properties](https://minecraft.wiki/w/Server.properties)
- The image resolves usernames with PlayerDB (`https://playerdb.co/api/player/minecraft/{input}`) by default. With `USER_API_PROVIDER=mojang` it uses `https://api.mojang.com/users/profiles/minecraft/{username}`. Base URLs can be overridden with `PLAYERDB_API_BASE_URL` / `MOJANG_API_BASE_URL`. In offline mode it generates offline UUIDs (`"OfflinePlayer:"+name`). (source code + doc) — [ManageUsersCommand.java](https://github.com/itzg/mc-image-helper/blob/master/src/main/java/me/itzg/helpers/users/ManageUsersCommand.java), [MojangUserApi.java](https://github.com/itzg/mc-image-helper/blob/master/src/main/java/me/itzg/helpers/users/MojangUserApi.java), [Server properties doc](https://docker-minecraft-server.readthedocs.io/en/latest/configuration/server-properties/)
- "Sometimes one or the other service can become overloaded, which is why there is the ability to switch providers." — [Server properties doc](https://docker-minecraft-server.readthedocs.io/en/latest/configuration/server-properties/)

### Inferences
- The task needs outbound HTTPS (NAT gateway or public IP) to sessionserver.mojang.com for player logins, and at startup to piston-meta/launchermeta, piston-data and playerdb.co/api.mojang.com.
- Supplying UUIDs instead of names in `WHITELIST` removes the startup dependency on a lookup service.
- A runtime `whitelist add <name>` also does an online profile lookup from inside the server.
- Keep `ONLINE_MODE=true` for a public server. Offline mode lets anyone impersonate any name.

### Gaps
- I did not find a primary source for which Mojang endpoint the vanilla server uses internally for runtime `whitelist add` name lookup. It is likely `api.minecraftservices.com` profile lookup, but that is unverified.

## 5. Mojang version manifest and world compatibility

### Takeaway
Poll `https://piston-meta.mojang.com/mc/game/version_manifest_v2.json`. Read `latest.release`, find the matching `versions[]` entry, fetch its `url` and verify it against `sha1`, then read `downloads.server.{url,sha1,size}` and `javaVersion.majorVersion`. World upgrades are one-way, so take a backup before changing VERSION, and never downgrade.

### Cited Findings
- Manifest URLs: v1 `https://piston-meta.mojang.com/mc/game/version_manifest.json`, v2 `https://piston-meta.mojang.com/mc/game/version_manifest_v2.json`. Top level: `latest.release`, `latest.snapshot`, `versions[]`. Each entry has `id`, `type` (release/snapshot/old_beta/old_alpha), `url`, `time`, `releaseTime`, and in v2 also `sha1` (of the version JSON) and `complianceLevel`. — [minecraft.wiki version_manifest.json](https://minecraft.wiki/w/Version_manifest.json)
- Live sample (2026-11-21): `latest = {"release":"26.3","snapshot":"26.4-snapshot-10"}`. The 26.3 entry is `url=https://piston-meta.mojang.com/v1/packages/ead839cb…/26.3.json`, `sha1=ead839cbccf0ddf013c3f935f2840080b5cb0d26`, `releaseTime=2026-09-15T11:23:02+00:00`. The downloaded file's SHA-1 matched. — [live manifest](https://piston-meta.mojang.com/mc/game/version_manifest_v2.json)
- The per-version JSON contains `"downloads":{"server":{"sha1":"33680f5f…","size":62294556,"url":"https://piston-data.mojang.com/v1/objects/33680f5f…/server.jar"}}` and `"javaVersion":{"component":"java-runtime-epsilon","majorVersion":25}`. — [26.3 version JSON](https://piston-meta.mojang.com/v1/packages/ead839cbccf0ddf013c3f935f2840080b5cb0d26/26.3.json)
- Note on the `time` field: entries are re-stamped. For example, the 26.3 `time` is 2026-11-18 while its `releaseTime` is 2026-09-15, so compare `id`/`releaseTime`, not `time`. — [live manifest](https://piston-meta.mojang.com/mc/game/version_manifest_v2.json)
- Versions use a new numbering scheme (26.1, 26.1-snapshot-1, 26.1-pre-1, 26.1-rc-1). — [itzg Minecraft versions doc](https://docker-minecraft-server.readthedocs.io/en/latest/versions/minecraft/)
- Upgrading a world rewrites its chunks so the older version can no longer read them, and restoring a pre-upgrade backup is the only safe rollback. — [GDLauncher docs](https://gdlauncher.com/docs/save-format-compatibility)
- Downgrading can crash the game or corrupt the world. — [MCDF wiki](https://mcdf.wiki.gg/wiki/Category:Java_Downgrade); [Minecraft Fandom Tutorials/Downgrading](https://minecraft.fandom.com/wiki/Tutorials/Downgrading)
- 26.1 snapshots restructured the world folder (dimensions/, players/), which concretely shows that format changes happen between versions. — [minecraft.wiki level format](https://minecraft.wiki/w/Java_Edition_level_format)

### Inferences
- Java checker logic: GET the manifest with `java.net.http.HttpClient`, parse it with Jackson, and compare `latest.release` to the pinned VERSION. On a change, alert, or kick off a pipeline that backs up, bumps VERSION and redeploys. Never auto-apply snapshots.
- A version check needs no auth. The manifest is a static CDN JSON, so polling once per hour or per day is plenty.

### Gaps
- I found no official Mojang statement on downgrade safety. The sources are community wikis and launcher docs.

## 6. RCON protocol and consistent-backup commands

### Takeaway
RCON is a TCP protocol of little-endian int32 frames: `length`, `requestId`, `type`, an ASCII payload ending in NUL, and a pad NUL. The types are 3 (login), 2 (command) and 0 (response). A failed auth returns requestId -1. Responses longer than 4096 bytes are fragmented. Detect the end by sending a follow-up packet with an unknown type: the server answers "Unknown request c8" for type 200. For backups, follow itzg's docker-mc-backup: `save-off`, then `save-all flush`, then an optional filesystem `sync`, then copy, then `save-on` (in a finally block).

### Cited Findings
- Packet: int32 length (bytes after the length field), int32 request ID, int32 type, NUL-terminated ASCII payload, one NUL pad byte, all little-endian. Type 3 is login (payload = password), 2 is command, 0 is response. A successful auth reply echoes the ID with type 2. ID -1 means auth failed. — [minecraft.wiki RCON](https://minecraft.wiki/w/RCON)
- Limits: client to server payload 1446 bytes (the wiki marks this "outdated?"); server to client payload 4096 bytes. To detect the end of a fragmented reply, use a payload under 4096 (not fully reliable), wait a fixed time, or send a second packet such as invalid type 200 and wait for "Unknown request c8". — [minecraft.wiki RCON](https://minecraft.wiki/w/RCON)
- Encoding: some servers send `§` as byte 0xA7, so decode as ISO-8859-1 or strip color codes. — [minecraft.wiki RCON](https://minecraft.wiki/w/RCON)
- Security: RCON is unencrypted and vulnerable to man-in-the-middle attacks, and exposing it to the internet is dangerous. The server.properties docs advise connecting only from localhost. — [minecraft.wiki RCON](https://minecraft.wiki/w/RCON), [minecraft.wiki server.properties](https://minecraft.wiki/w/Server.properties)
- `save-off` stops writing level files, except player, advancement and stat files, so they can be copied. Changes are queued, and the setting resets on restart. `save-all` saves players right away and chunks gradually. `save-all flush` saves all chunks immediately and freezes the server "for a short time". Permission level 4. — [minecraft.wiki /save](https://minecraft.wiki/w/Commands/save)
- Response strings (26.3 en_us.json): `Automatic saving is now disabled`, `Automatic saving is now enabled`, `Saving is already turned off`, `Saving is already turned on`, `Saving the game (this may take a moment!)`, `Saved the game`, `Unable to save the game (is there enough disk space?)`. (extracted from server.jar 26.3) — [26.3 server.jar](https://piston-data.mojang.com/v1/objects/33680f5f2ac32864d6d7cf5e56a705fdb3e05f4c/server.jar)
- docker-mc-backup sequence (source code): `rcon-cli save-off` with retries, `trap 'retry 5 5s rcon-cli save-on' EXIT`, `rcon-cli save-all flush`, `sync` if `ENABLE_SYNC` (default true), the backup, then `rcon-cli save-on`. `ENABLE_SAVE_ALL=false` exists for servers that hang on save-all, and is only safe if autosave is on. — [backup-loop.sh](https://github.com/itzg/docker-mc-backup/blob/master/scripts/opt/backup-loop.sh), [docker-mc-backup README](https://github.com/itzg/docker-mc-backup)
- docker-mc-backup environment: `RCON_HOST` (localhost), `RCON_PORT` (25575), `RCON_PASSWORD` (default `minecraft`), `RCON_PASSWORD_FILE`, `RCON_RETRIES` (5), `RCON_RETRY_INTERVAL` (10s). `BACKUP_METHOD` is tar, rsync, restic or rclone. S3 works through restic or rclone. `BACKUP_INTERVAL` defaults to 24h. `PAUSE_IF_NO_PLAYERS` is supported. — [docker-mc-backup README](https://github.com/itzg/docker-mc-backup)

### Inferences
- In practice, the vanilla RCON handler runs the command on the main server thread and replies after it finishes. So the "Saved the game" reply to `save-all flush` means the flush is complete, which is the assumption docker-mc-backup relies on. Still, assert on the reply text and use a generous socket read timeout (60s or more on large worlds), because the main thread is frozen during the flush.
- Gotchas: always run `save-on` in a `finally` block, or autosave stays off until restart and is not persisted. Treat "Saving is already turned off" as non-fatal. Disable `broadcast-rcon-to-ops` (`BROADCAST_RCON_TO_OPS=false`) if ops should not see backup spam. After `save-all flush` on EFS, fsync/`sync` adds safety before snapshotting.
- Keep RCON commands short, well under 1446 bytes.

### Gaps
- I did not read decompiled vanilla source to prove that the RCON reply is sent only after the flush completes. That claim is inferred from itzg's design and common practice.

## 7. Java RCON client: library vs hand-written

### Takeaway
No Java RCON library on Maven Central is clearly well maintained. The candidates are tiny, stale or single-release projects. Recommendation: write a roughly 100-150 line client on Java 25 using `java.net.Socket` with read timeouts and a little-endian `ByteBuffer`. Use auth with request-ID checks, an incrementing request ID, and end-of-response detection with a type-200 sentinel packet. The protocol is small and fully specified, and the backup path depends on correct timeout and fragment handling.

### Cited Findings
- `com.github.t9t.minecraft-rcon-client:minecraft-rcon-client` 1.0.0 was last published in 2017. — [Maven Central metadata](https://repo1.maven.org/maven2/com/github/t9t/minecraft-rcon-client/minecraft-rcon-client/maven-metadata.xml), [GitHub](https://github.com/t9t/minecraft-rcon-client)
- `nl.vv32.rcon:rcon` 1.2.0 was last published 2022-04. — [Maven Central metadata](https://repo1.maven.org/maven2/nl/vv32/rcon/rcon/maven-metadata.xml), [libraries.io](https://libraries.io/maven/nl.vv32.rcon:rcon)
- `io.github.frailty9:rcon-client` 1.0.0 has a single release, published 2025-11. — [Maven Central metadata](https://repo1.maven.org/maven2/io/github/frailty9/rcon-client/maven-metadata.xml), [mvnrepository](https://mvnrepository.com/artifact/io.github.frailty9/rcon-client/versions)
- `org.glavo:rcon-java` 3.0 was published 2024-12. — [Maven Central search](https://search.maven.org/solrsearch/select?q=rcon&rows=40&wt=json)
- rkon-core (kr5ch / kronos666) is distributed through JitPack, not Central, as is MrGraversen/minecraft-rcon. — [rkon-core GitHub](https://www.github.com/kr5ch/rkon-core), [JitPack rkon-core](https://jitpack.io/p/kronos666/rkon-core), [MrGraversen/minecraft-rcon](https://www.github.com/MrGraversen/minecraft-rcon)
- Cavarest "Rcon" (v0.2.1) is pure Java with no dependencies. It handles multi-packet responses (with an ACTIVE_PROBE or TIMEOUT strategy) and supports sync and async calls. Its Maven coordinates and Central availability were not stated. — [cavarest.github.io/rcon](https://cavarest.github.io/rcon)

### Inferences
- Hand-written client design: a `record Packet(int id, int type, String body)`. Write `len=4+4+body.length+2` little-endian, then id, type, body bytes, `0,0`. Read the length (reject values outside 10..4110 or so), then id, type and body. Login with type 3 and fail if the reply id is -1. For `exec(cmd)`, send a type-2 command with id N, then a type-200 packet with id N+1, and concatenate type-0 replies with id N until the packet with id N+1 arrives. Set `socket.setSoTimeout(...)`. Hold the client in a single-threaded executor, because one connection must not interleave requests. Strip `§.` codes from replies. Unit-test against a fake server, or Testcontainers running `itzg/minecraft-server`.
- If a library is preferred, check cavarest or glavo rcon-java first, since they are the most recent, but vet their code. rkon-core is not on Central.

### Gaps
- I did not confirm whether the vanilla server actually answers the type-200 sentinel in 26.x. The wiki documents "Unknown request c8" without stating a version. Verify with an integration test.

## 8. Should the RCON port be exposed?

### Takeaway
No. Do not publish 25575 outside the task or VPC. RCON is plaintext, guarded only by a password, and has full console power. Reach it over localhost from a sidecar in the same task (awsvpc tasks share a network namespace), or through an ECS Exec / `rcon-cli` path, and expose only 25565/tcp publicly.

### Cited Findings
- RCON "is not encrypted and may be vulnerable to man-in-the-middle attacks", and exposing it to the internet is dangerous. — [minecraft.wiki RCON](https://minecraft.wiki/w/RCON)
- The wiki recommends connecting to rcon only from localhost. — [minecraft.wiki server.properties](https://minecraft.wiki/w/Server.properties)
- The itzg Dockerfile comment says users "MUST ... change RCON_PASSWORD". docker-mc-backup's default password is the well-known `minecraft`. — [Dockerfile](https://github.com/itzg/docker-minecraft-server/blob/master/Dockerfile), [docker-mc-backup README](https://github.com/itzg/docker-mc-backup)

### Inferences
- On ECS: keep 25575 out of the security group ingress, or allow it only from the control-plane's security group inside the VPC if a separate service must call it. Keep the password in Secrets Manager and inject it into both containers.
- In-task options: a sidecar backup container reaching `localhost:25575`, or `aws ecs execute-command ... rcon-cli whitelist add X`.

### Gaps
- None material.
