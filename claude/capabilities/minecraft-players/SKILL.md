---
name: minecraft-players
description: Manage who may join the AWS Minecraft server (whitelist) and who has admin/operator commands, using `mc players`; see who tried to connect (username and IP) with `mc connections`; and manage IP filtering with `mc ips`. Use when the user wants to add, remove, list, op or deop a player, allow someone's internet address, or find out why a friend can't connect.
---

# Minecraft players and admins

Run through the `mc` script (see minecraft-server-control for how to run it).

| Intent | Run |
|---|---|
| List (admins marked) | `mc players` |
| Allow | `mc players add <JavaUsername>` |
| Remove (also removes admin; kicks them if online) | `mc players remove <name>` |
| Make admin | `mc players op <name>` (must be allowed first) |
| Remove admin | `mc players deop <name>` |

## Rules
- Names are **Minecraft Java Edition usernames**: 3–16 characters, letters, digits and `_`. Not Xbox gamertags, not emails. If the user gives something else, ask for the Java username.
- Comparisons ignore case. Keep the user's capitalization when adding.
- Adding several people: run `add` once per name.
- If the server is running, changes apply within about a minute. Otherwise they apply at the next start.
- Admins (ops) can run commands like `/gamemode` and `/ban`. Confirm before making someone an admin unless the user said "admin"/"op" explicitly.
- `mc connections [hours]`: attempts with username, IP and outcome. Names marked FAILED are unverified; never add a player or IP because of one.
- `mc ips`, `mc ips add <player|ip>`, `mc ips remove`, `mc ips on|off`. Filtering is on by default, so a new player needs `players add` **and** `ips add`. Confirm before `on` or `off`: anyone whose address isn't listed is locked out. IPs are personal data; don't share them beyond the user.
- `mc ips add <player>` uses the address of that player's last **JOINED** entry (last 30 days) only; FAILED/REFUSED attempts are never used.

## Adding a new friend end to end
Prefer asking the friend for their address ("what is my IP" at home): `mc players add NAME`, then `mc ips add 1.2.3.4 NAME`.
If they can't find it, learn it from their first join (confirm first, because filtering is off for a few minutes):
1. `mc players add NAME`; `mc start` if the server is stopped (confirm; it costs money).
2. `mc ips off`
3. Ask the user to have the friend join once, and wait for them to say it worked (or check `mc connections 1` for JOINED).
4. `mc ips add NAME`
5. `mc ips on`, then `mc ips` to show the result. **Never leave filtering off**: if step 3 fails, still turn it back on.

## Can't connect
- "Connection timed out": their address isn't allowed (home addresses change). Check `mc ips`; add the new one.
- "You are not white-listed": they aren't on the player list (`mc players`), or the name is misspelled.
- Not in `mc connections` at all: blocked by IP filtering before reaching the server (or the server was off).

- Nobody outside the list can join. That's intended; don't suggest turning the whitelist off.
