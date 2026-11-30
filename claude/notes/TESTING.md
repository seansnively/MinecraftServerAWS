# Live test plan (for Claude)

First AWS deploy and end-to-end verification. Nothing here has run yet. Unit and integration tests do not replace it.

## Rules
- **Ask the user before:** bootstrap, deploy, destroy, anything that deletes data, and each start (it costs money and stays on: no schedule, no idle stop).
- Stop the server at the end of every session and confirm the instance is gone (T-40). Never leave it running between turns.
- Use throwaway worlds until section E passes.
- Record PASS / FAIL / SKIPPED with date, evidence and measured time. Never mark PASS from code reading. On FAIL: stop, get logs, fix, add a regression test, rerun the section.
- Don't write real usernames, IPs, emails or account numbers in this file; it is pushed to GitHub. Write "owner", "second player", "hotspot".
- Follow the AWS tool rules of the session. If no AWS tool is available, ask the user to run the command with `!`.
- [U] = needs the user (Minecraft client, inbox, console).

## Suspected problems: check these first
| ID | Suspicion | Why | If true |
|---|---|---|---|
| S1 | ~~Deploy fails on Lambda concurrency~~ **Ruled out 2026-11-29: account limit is 1000** | Reconciler reserves 1; AWS requires 10 left unreserved; new accounts may have a limit of 10 | Remove the reservation |
| S2 | **Fixed in code 2026-11-29; verify live:** `mc stop` waits until no task is still stopping, then confirms a new shutdown save exists (else warns and exits 1) | runningCount drops while containers still stop | Check T-40 timings |
| S3 | **Fixed in code 2026-11-29; verify live:** world/restore commands refuse while STOPPING; `mc start` waits | same | Check T-40, T-48 |
| S4 | ECS agent starts before the EIP is attached | Assumed: ecs.service follows cloud-init | Delay the agent in user data |
| S5 | `backup` doesn't get its full stop window | Stop order and per-container timeouts are assumed | Adjust timeouts or signal handling |
| S6 | Schedule start/stop does nothing | `Cluster`/`Service`/`DesiredCount` casing unverified | Fix ScheduleReconciler input |
| S7 | Back-to-back `mc ips` commands error | Prefix list is still modifying | Retry in both scripts |
| S8 | `mc ips add PLAYER` finds nothing | "logged in with entity id" line never seen from the real server | Fix both patterns and the dashboard query |
| S9 | Memory reservations don't fit the instance | Registered memory was assumed | Lower container memory |
| S10 | A redeploy resets desiredCount or IP entries | CloudFormation behavior assumed | Change the resources |

## A. Before deploying
| ID | Test | Expected | Result |
|---|---|---|---|
| T-01 | `npm test`, `./gradlew build integrationTest` | All pass | |
| T-02 | Identity, region, Lambda concurrency (S1), EC2 vCPU and Elastic IP quotas | Right account; enough room | |
| T-03 | `cdk diff` with the user | Only expected resources; no schedule sessions; prefix list empty | |
| T-04 | Schedule has `weekly: {}`; local settings are git-ignored | Confirmed | |

## B. Deploy
| ID | Test | Expected | Result |
|---|---|---|---|
| T-10 | Bootstrap and deploy (record minutes) | CREATE_COMPLETE | |
| T-11 | Outputs; `mc setup`, `mc status`, `mc address` | STOPPED; address shown | |
| T-12 | Nothing running: 0 instances, desired 0, empty schedule group | Confirmed | |
| T-13 | [U] Subscription email | Confirmed | |
| T-14 | Operator policy as a non-admin: status, start, stop, players, ips, connections, world list | Allowed; deploy denied | |
| T-15 | Both dashboards open | No widget errors | |

## C. First start
| ID | Test | Expected | Result |
|---|---|---|---|
| T-20 | `mc start` with an empty IP list | Warns nobody can connect | |
| T-21 | `mc start` to Ready (record minutes) | Healthy within 15 min | |
| T-22 | Instance public IP equals the EIP before the task starts (S4) | Equal | |
| T-23 | Container order and memory (S9) | restore exits 0, minecraft HEALTHY, backup runs | |
| T-24 | Port 25575 from the internet | Closed | |
| T-25 | Metrics after 5 minutes | PlayersOnline, TickTimeMs, ServerUp present | |

## D. Who can connect
| ID | Test | Expected | Result |
|---|---|---|---|
| T-30 | [U] Owner, IP allowed and on the player list | Joins; admin commands work | |
| T-31 | [U] Same account from a hotspot | Server unreachable; no entry in connections | |
| T-32 | [U] Second account, IP allowed, not listed | Refused; connections shows name, IP, REFUSED | |
| T-33 | `players add` while running (record seconds) | Can join within ~1 min | |
| T-34 | `connections` after a join (S8) | JOINED with the public IP, not an internal one | |
| T-35 | `ips off`, hotspot joins, `ips add PLAYER`, `ips on` (S7) | Works; hotspot address added | |
| T-36 | `ips remove` while that player is connected | Record: stays or drops | |
| T-37 | [U] `players remove` while connected | Kicked within ~1 min; docs say so | |
| T-38 | op / deop while connected | Takes effect within ~1 min | |

## E. Saving, stopping, restoring (most important)
| ID | Test | Expected | Result |
|---|---|---|---|
| T-39 | [U] Place marker A; `world save a` | manual/ save appears | |
| T-40 | `mc stop` with a player on (S2, S3, S5). Record times: kick, snapshot upload, task STOPPED, command return, instance gone | Upload before the command claims it; instance terminated; EIP kept | |
| T-41 | Start again | Marker A, inventory and position intact | |
| T-42 | [U] Play 80 min, watch auto/ saves | One per 15 min; never more than 4 | |
| T-43 | Leave empty 35 min | No repeated auto saves | |
| T-44 | [U] Place marker B, stop, `world select` the save labelled a | B gone, A present | |
| T-45 | `mc restore latest` after choosing an old save, before starting | Continues from the newest save | |
| T-46 | Kill the minecraft container (ask first) | Crash email; restarts; loss under 15 min | |
| T-47 | Corrupt a COPY of a throwaway world's newest save (ask first) | Falls back to an older one; email sent | |
| T-48 | Immediately `mc start` after `mc stop` | No world conflict or lost save | |

## F. Worlds and versions
| ID | Test | Expected | Result |
|---|---|---|---|
| T-50 | `world new t1 --creative --seed 12345` | Creative; `/seed` is 12345; list shows both | |
| T-51 | `world new t2` | Survival; seed appears in list after the first save | |
| T-52 | Switch t1, t2 and back | Each keeps its mode and builds | |
| T-53 | `world new old --version OLDER`, play, stop, `load --upgrade`, `start --update` | pre-update save made BEFORE the version changes; email | |
| T-54 | Select the pre-update save | Opens on the older version with updates paused; survives a second restart | |
| T-55 | `version hold on`, then `start --update` | Version unchanged | |
| T-56 | Delete t2 | Refused if active; otherwise newest save in _trash | |

## G. Schedule, alerts, redeploy
| ID | Test | Expected | Result |
|---|---|---|---|
| T-60 | Add a 30+ minute one-off about 30 min ahead (S6) | Update, start and stop run on time | |
| T-61 | `schedule set` an invalid file | Not saved; clear error | |
| T-62 | Put invalid YAML directly in the parameter, then restore it | Alert email; schedules unchanged | |
| T-63 | Return to `weekly: {}` | Schedule group empty | |
| T-64 | Console Start and Stop runbooks | Work | |
| T-65 | `mc deploy` while running | Refused | |
| T-66 | No-op and size-change redeploy, stopped (S10) | Players, IPs, schedule, world unchanged; stays stopped | |
| T-67 | Costs dashboard and Cost Explorer after 3 days | Compare with the ~$6/month estimate | |

## H. Scripts and skills
| ID | Test | Expected | Result |
|---|---|---|---|
| T-70 | Script tests with `pwsh` installed | Pass | |
| T-71 | mc.ps1 on real Windows PowerShell 5.1, every command | Same as bash | |
| T-72 | Each Claude skill once | Right commands; asks before risky ones | |
| T-73 | A non-technical person follows GETTING_STARTED.md alone | Note every place they get stuck | |

## Exit criteria
Safe to use for real: A to E all PASS and S1 to S5 resolved. Done: every row has a result, docs match what happened, TASKS 5.6, 5.7 and 7.6 closed.

## Log
| Date | ID | Result | Evidence |
|---|---|---|---|
| 2026-11-29 | T-02 | partial | Identity checked by the owner (an admin-named IAM user in the expected account); Lambda concurrency 1000/1000 unreserved, so S1 is ruled out. Still to check: EC2 and EIP quotas. |
| 2026-11-29 | T-02 | partial | The deploying IAM user has AdministratorAccess. EC2 and EIP quotas are still unchecked. |
| 2026-11-29 | S2/S3 | code fix | bash + PowerShell: server_state() adds STOPPING (tasks with desired STOPPED not yet STOPPED). 4 new script tests. Live check pending. |
| 2026-11-29 | T-10 | PASS | Bootstrap, then deploy CREATE_COMPLETE in 401 s (98 resources, both images built). |
| 2026-11-29 | T-11 | PASS | `mc setup`, `mc status` show STOPPED, the address, main-26.3 and 26.3. |
| 2026-11-29 | T-12 | PASS | ASG desired 0 with 0 instances; schedule group empty; reconciler Lambda (java25) ran on deploy and reconciled 0 schedules. IP list ON and empty; player list has the owner (admin). |
| 2026-11-29 | T-13 | PASS | Alert email subscription confirmed (SNS shows a confirmed subscription). Billing alerts enabled; AWS/Billing metrics present. |
| 2026-11-29 | T-35 | PASS (owner) | `ips off`, owner joined, `ips add <player>` added the joined-from address, `ips on`. One FAILED attempt before the JOINED one (normal first-connect sign-in). |
| 2026-11-29 | T-34 | PASS | The vanilla 26.3 join line `NAME[/IP:PORT] logged in with entity id` matched; `connections` shows JOINED with the public IP. |
| 2026-11-29 | T-21 | PASS | `world new build --creative` then `mc start`: restore 23:40:39, Done 23:41:10 (3.1 s world gen), backup sidecar 23:41:31. |
| 2026-11-29 | T-23 | PASS | restore exited, minecraft healthy, backup sidecar running; only JVM native-access/Unsafe warnings. |
| 2026-11-29 | T-25 | PASS | PlayersOnline 1, ServerUp 1, TickTimeMs avg 3.0 / max 6.6 on m8g.large, LastBackupAgeSeconds present. |
| 2026-11-29 | T-40 | partial | `mc stop` with the owner online returned "Final backup saved" (shutdown/, 12.4 MB) and exit 0. Stop came 14 min after start, so no auto/ save yet (T-42 still open). Timings and instance-gone not recorded. |
| 2026-11-29 | change | - | `viewDistance`/`simulationDistance` added to server.yaml (owner wants 32); size medium -> large. Needs a deploy. |
| 2026-11-29 | T-40 | timing | Instance terminated by ECS managed scale-in at 00:22 UTC, 27 min after the 23:55 shutdown save (longer than the ~15 min expected; about 4 cents extra per session). EIP kept, unassociated. |
| 2026-11-29 | deploy | PASS | Redeploy in 69 s with the server stopped: task def rev 2 (VIEW_DISTANCE 32, SIMULATION_DISTANCE 10, MEMORY 10G, 14336 MiB), launch template v2 m8g.xlarge. Settings, world, players and IP list untouched. |
