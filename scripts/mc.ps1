<#
.SYNOPSIS
  mc: everyday controls for the Minecraft server on AWS (Windows / PowerShell).

.DESCRIPTION
  Same commands as the Mac/Linux `mc` script. Run `mc help` (or `.\mc.ps1 help`) for the list.
  Needs the AWS CLI v2, signed in to the account (`aws login` / `aws sso login`).
  Works in Windows PowerShell 5.1 and PowerShell 7+.
#>
[CmdletBinding()]
param([Parameter(ValueFromRemainingArguments = $true)] [string[]] $Arguments)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 3.0

function EnvOr([string] $name, [string] $default) {
  $v = [Environment]::GetEnvironmentVariable($name)
  if ([string]::IsNullOrEmpty($v)) { return $default } else { return $v }
}

$Script:Region = EnvOr 'MC_REGION' 'us-east-1'
$Script:ConfigFile = EnvOr 'MC_CONFIG' (Join-Path $HOME '.minecraft-aws')
$Script:AwsCli = EnvOr 'MC_AWS_CLI' 'aws'
$Script:PollSeconds = [int](EnvOr 'MC_POLL_SECONDS' '10')
$Script:Manifest = 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
$Script:Server = ''
$Script:Outputs = $null

class McError : System.Exception { McError([string] $m) : base($m) {} }

# ------------------------------------------------------------------------------------------------ helpers

function Fail([string] $msg) { throw [McError]::new($msg) }
function Say([string] $msg = '') { Write-Output $msg }

function Invoke-Aws {
  param([string[]] $AwsArgs, [switch] $AllowFailure)
  $all = @('--region', $Script:Region, '--output', 'text') + $AwsArgs
  $out = & $Script:AwsCli @all 2>$null
  if ($LASTEXITCODE -ne 0 -and -not $AllowFailure) { Fail "AWS command failed: $($AwsArgs[0]) $($AwsArgs[1])" }
  if ($LASTEXITCODE -ne 0) { return $null }
  if ($null -eq $out) { return '' }
  return (($out | ForEach-Object { "$_" }) -join "`n").TrimEnd()
}

function Load-Server {
  if (-not $Script:Server) { $Script:Server = EnvOr 'MC_SERVER' '' }
  if (-not $Script:Server -and (Test-Path $Script:ConfigFile)) {
    $line = Get-Content $Script:ConfigFile | Where-Object { $_ -like 'server=*' } | Select-Object -First 1
    if ($line) { $Script:Server = $line.Substring(7) }
  }
  if (-not $Script:Server) { Fail 'no server selected. Run:  mc setup   (or see the names with: mc servers)' }
}

function Out-Value([string] $key) {
  if ($null -eq $Script:Outputs) {
    $text = Invoke-Aws -AllowFailure @('cloudformation', 'describe-stacks', '--stack-name', "Minecraft-$($Script:Server)",
      '--query', 'Stacks[0].Outputs[].[OutputKey,OutputValue]')
    if ($null -eq $text) { Fail "can't find the stack Minecraft-$($Script:Server). Is it deployed, and are you signed in to the right AWS account?" }
    $Script:Outputs = @{}
    foreach ($l in ($text -split "`n")) { $p = $l -split "`t", 2; if ($p.Count -eq 2) { $Script:Outputs[$p[0]] = $p[1] } }
  }
  if (-not $Script:Outputs.ContainsKey($key)) { Fail "stack output '$key' is missing (redeploy with: mc deploy)" }
  return $Script:Outputs[$key]
}

function ParamName([string] $n) { "/minecraft/$($Script:Server)/$n" }
function Get-Param([string] $n) { Invoke-Aws @('ssm', 'get-parameter', '--name', (ParamName $n), '--query', 'Parameter.Value') }
function Set-Param([string] $n, [string] $v) {
  Invoke-Aws @('ssm', 'put-parameter', '--name', (ParamName $n), '--type', 'String', '--overwrite', "--value=$v") | Out-Null
}

function Test-Player([string] $n) { $n -cmatch '^[A-Za-z0-9_]{3,16}$' }
function Test-WorldName([string] $n) { ($n -cmatch '^[a-z][a-z0-9-]{0,23}$') -and -not $n.EndsWith('-') }

# Player lists are stored as "Alice,Bob", or "-" for nobody.
function Split-Names([string] $v) { if ($v -eq '-' -or -not $v) { return @() } else { return @($v -split ',' | Where-Object { $_ }) } }
function Join-Names([string[]] $names) { if ($names.Count -eq 0) { '-' } else { $names -join ',' } }
function Has-Name([string] $list, [string] $name) { @(Split-Names $list | Where-Object { $_ -ieq $name }).Count -gt 0 }

function Get-ServiceCounts {
  $t = Invoke-Aws @('ecs', 'describe-services', '--cluster', (Out-Value ClusterName), '--services', (Out-Value ServiceName),
    '--query', 'services[0].[desiredCount,runningCount,pendingCount]')
  $p = $t -split "\s+"
  [pscustomobject]@{ Desired = [int]$p[0]; Running = [int]$p[1]; Pending = [int]$p[2] }
}
# Tasks ECS is still shutting down (the final backup runs then, after runningCount is already 0).
function Get-StoppingTasks {
  $arns = Invoke-Aws @('ecs', 'list-tasks', '--cluster', (Out-Value ClusterName), '--service-name', (Out-Value ServiceName),
    '--desired-status', 'STOPPED', '--query', 'taskArns')
  $list = @($arns -split '\s+' | Where-Object { $_ -and $_ -ne 'None' })
  if ($list.Count -eq 0) { return 0 }
  [int](Invoke-Aws (@('ecs', 'describe-tasks', '--cluster', (Out-Value ClusterName), '--tasks') + $list + @('--query', "length(tasks[?lastStatus!='STOPPED'])")))
}
function Get-ServerState { # RUNNING | STARTING | STOPPING | STOPPED
  $c = Get-ServiceCounts
  if ($c.Desired -eq 0) {
    if (($c.Running + $c.Pending) -gt 0 -or (Get-StoppingTasks) -gt 0) { 'STOPPING' } else { 'STOPPED' }
  } elseif ($c.Running -gt 0) { 'RUNNING' } else { 'STARTING' }
}
function Test-Running { (Get-ServerState) -ne 'STOPPED' }
function Assert-Stopped {
  switch (Get-ServerState) {
    'STOPPED' { }
    'STOPPING' { Fail 'the server is still stopping and saving its final backup. Wait a few minutes (or run: mc stop, which waits)' }
    default { Fail 'the server is running. Stop it first with:  mc stop' }
  }
}
function Get-ShutdownSaveSince([string] $world, [string] $since) {
  $t = Invoke-Aws -AllowFailure @('s3api', 'list-objects-v2', '--bucket', (Out-Value BackupBucketName), '--prefix', "$(WorldPrefix $world)shutdown/", '--query', 'Contents[].Key')
  @("$t" -split '\s+' | Where-Object { $_ -match '\.tar\.gz$' -and [string]::CompareOrdinal(($_ -split '/')[-1], $since) -ge 0 } | Sort-Object) | Select-Object -Last 1
}

function Get-MinecraftHealth {
  $task = Invoke-Aws @('ecs', 'list-tasks', '--cluster', (Out-Value ClusterName), '--service-name', (Out-Value ServiceName), '--query', 'taskArns[0]')
  if (-not $task -or $task -eq 'None') { return '' }
  Invoke-Aws @('ecs', 'describe-tasks', '--cluster', (Out-Value ClusterName), '--tasks', $task,
    '--query', "tasks[0].containers[?name=='minecraft'].healthStatus | [0]")
}

function Get-LatestRelease {
  $curl = EnvOr 'MC_CURL' ''
  try {
    if ($curl) { $json = (& $curl -fsS $Script:Manifest) -join '' } else { $json = (Invoke-WebRequest -UseBasicParsing $Script:Manifest).Content }
    return ($json | ConvertFrom-Json).latest.release
  } catch { return '' }
}

function WorldPrefix([string] $w) { "worlds/$($Script:Server)/$w/" }
function Get-WorldFile([string] $w, [string] $file) {
  $all = @('--region', $Script:Region, 's3', 'cp', "s3://$(Out-Value BackupBucketName)/$(WorldPrefix $w)$file", '-')
  $out = & $Script:AwsCli @all 2>$null
  if ($LASTEXITCODE -ne 0 -or -not $out) { return $null }
  try { return (($out -join "`n") | ConvertFrom-Json) } catch { return $null }
}
function Test-WorldExists([string] $w) {
  $k = Invoke-Aws -AllowFailure @('s3api', 'list-objects-v2', '--bucket', (Out-Value BackupBucketName), '--prefix', (WorldPrefix $w),
    '--max-items', '1', '--query', 'Contents[0].Key')
  [bool]($k -and $k -ne 'None')
}
function Get-UtcStamp { (Get-Date).ToUniversalTime().ToString("yyyy-MM-dd'T'HH-mm-ss'Z'") }
function Prop($obj, [string] $name) { if ($obj -and $obj.PSObject.Properties[$name]) { $obj.$name } else { $null } }

function Get-WorldIds {
  $t = Invoke-Aws @('s3api', 'list-objects-v2', '--bucket', (Out-Value BackupBucketName), '--prefix', "worlds/$($Script:Server)/",
    '--delimiter', '/', '--query', 'CommonPrefixes[].Prefix')
  @($t -split '\s+' | Where-Object { $_ -and $_ -ne 'None' } | ForEach-Object { ($_.TrimEnd('/') -split '/')[-1] } | Where-Object { -not $_.StartsWith('_') })
}
function Format-World([string] $id) {
  $m = Get-WorldFile $id 'WORLD.json'
  $v = @('gameMode', 'createdVersion', 'lastVersion', 'seed', 'lastPlayedAt' | ForEach-Object { $x = Prop $m $_; if ($x) { "$x" } else { '-' } })
  if ($v[4] -eq '-') { $v[4] = 'never' }
  '{0,-28} {1,-9} {2,-8} {3,-8} {4,-21} {5}' -f $id, $v[0], $v[1], $v[2], $v[3], $v[4]
}
function Get-Saves([string] $id) { # newest first, by the timestamp in the file name
  $t = Invoke-Aws -AllowFailure @('s3', 'ls', "s3://$(Out-Value BackupBucketName)/$(WorldPrefix $id)", '--recursive')
  @("$t" -split "`n" | Where-Object { $_ -match '\.tar\.gz$' } | ForEach-Object {
    $p = $_.Trim() -split '\s+'; $k = $p[3] -split '/'; $f = $k[-1]
    [pscustomobject]@{ Key = $p[3]; File = $f; Text = ('{0} {1}  {2,-10}  Minecraft {3,-8} {4,6:N1} MB' -f $f.Substring(0, 10), $f.Substring(11, 8).Replace('-', ':'), $k[-2], (Get-SaveVersion $f), ([double]$p[2] / 1MB)) }
  } | Sort-Object File -Descending)
}
function Get-SaveVersion([string] $key) { ($key -replace '\.tar\.gz$', '') -replace '^.*_', '' }
function Read-Choice([string] $prompt, [int] $max) {
  $answer = Read-Host $prompt
  if (-not $answer) { return 0 }
  if ($answer -notmatch '^[1-9][0-9]{0,3}$' -or [int]$answer -gt $max) { Fail "'$answer' is not one of the numbers" }
  return [int]$answer
}
function Set-ActiveWorld([string] $id, [bool] $upgrade) {
  if (-not (Test-WorldExists $id)) { Fail "no world named $id (see: mc world list)" }
  $last = Prop (Get-WorldFile $id 'WORLD.json') 'lastVersion'
  if (-not $last) { $last = ($id -split '-')[-1] }
  # Always start from the world's own version; the update check upgrades it after taking a backup.
  Set-Param active-world $id; Set-Param restore-key 'latest'; Set-Param version $last
  if ($upgrade) {
    Set-Param hold-version 'false'
    Say "Loaded $id. It will be upgraded to the newest Minecraft version at the next update check (or now: mc start --update)."
    Say 'Upgrading is one-way: a backup of the old version is kept in its pre-update backups.'
  } else {
    Set-Param hold-version 'true'
    Say "Loaded $id on Minecraft $last. Automatic updates are paused while it is active (mc version hold off to resume)."
  }
}
function Set-Save([string] $key) { # opens on the Minecraft version it was saved with
  $v = Get-SaveVersion $key
  if ($v -ne (Get-Param version)) {
    Set-Param version $v; Set-Param hold-version 'true'
    Say "This save is from Minecraft $v, so the server will run $v. Automatic updates are paused (mc version hold off to resume)."
  }
  Set-Param restore-key $key
  Say "OK. The next start (mc start) will restore: $key"
}

function Wait-Until([scriptblock] $done, [int] $timeoutSeconds) {
  $waited = 0
  while ($waited -lt $timeoutSeconds) {
    if (& $done) { return $true }
    Write-Host -NoNewline '.'
    Start-Sleep -Seconds $Script:PollSeconds
    $waited += [Math]::Max($Script:PollSeconds, 1)
  }
  return $false
}

# ----------------------------------------------------------------------------------------------- commands

function Cmd-Help {
  @'
mc: control your Minecraft server

  mc servers                     list the Minecraft servers in this AWS account
  mc setup [server-name]         remember which server these commands control (finds it if there is only one)
  mc status                      is it running? address, world, version, next sessions
  mc address                     the address players type into Minecraft
  mc start [--update]            start now (--update: check for a new Minecraft version first)
  mc stop                        stop now (takes a final backup first)

  mc schedule show               print the schedule
  mc schedule edit               edit the schedule (validated before it is saved)
  mc schedule check <file>       validate a schedule file without saving it
  mc schedule set <file>         validate a schedule file, then save it

  mc players                     list who can join
  mc players add <name>          allow a player (Minecraft Java username)
  mc players remove <name>       remove a player
  mc players op <name>           give a player admin commands
  mc players deop <name>         take admin commands away

  mc connections [hours]         who tried to connect: username, IP, let in or not (default: last 24 hours)
  mc ips                         is IP filtering on, and which addresses are allowed
  mc ips add <address|player>    allow an address (a player name = the address they last joined from)
  mc ips remove <address|player> stop allowing it
  mc ips on | off                only let allowed addresses connect / let any address connect

  mc world list                  all worlds on this server
  mc world select                pick a world, then one of its saves, from numbered lists
  mc world new <name> [--survival|--creative] [--seed <seed>] [--version <v>]
                                 start a fresh world (default: survival, random seed, newest Minecraft)
  mc world load <world> [--upgrade]  switch to another world (stays on its own version unless --upgrade)
  mc world save [label]          take a backup now that is kept forever
  mc world delete <world>        delete a world (kept in the trash for 30 days)

  mc backups [world]             list backups of a world (default: the active one)
  mc restore <backup-key>        restore that backup on the next start
  mc version                     current Minecraft version and update settings
  mc version hold on|off         pause / resume automatic updates
  mc logs [minecraft|backup|restore|update]   live server logs (Ctrl-C to stop)
  mc deploy                      apply changes to config/server.yaml (server must be stopped)

Options: --server <name> (or set MC_SERVER) to pick a server.
'@
}

# Server names in this AWS account: stacks called Minecraft-<name>.
function Get-ServerNames {
  $text = Invoke-Aws @('cloudformation', 'list-stacks', '--stack-status-filter', 'CREATE_COMPLETE', 'UPDATE_COMPLETE',
    'UPDATE_ROLLBACK_COMPLETE', 'UPDATE_IN_PROGRESS', 'UPDATE_COMPLETE_CLEANUP_IN_PROGRESS',
    '--query', "StackSummaries[?starts_with(StackName, 'Minecraft-')].StackName")
  return @($text -split "[`t`n]" | Where-Object { $_ -match '^Minecraft-[a-z0-9-]+$' } | ForEach-Object { $_.Substring(10) } | Sort-Object -Unique)
}
function Assert-SignedIn {
  if ($null -eq (Invoke-Aws -AllowFailure @('sts', 'get-caller-identity', '--query', 'Account'))) { Fail 'you are not signed in to AWS. Run:  aws login' }
}
function No-ServersMessage { "no Minecraft servers found in this AWS account ($($Script:Region)). Are you signed in to the right account? Run:  aws login" }

function Cmd-Servers {
  Assert-SignedIn
  $names = Get-ServerNames
  if ($names.Count -eq 0) { Fail (No-ServersMessage) }
  $current = ''
  if (Test-Path $Script:ConfigFile) {
    $line = Get-Content $Script:ConfigFile | Where-Object { $_ -like 'server=*' } | Select-Object -First 1
    if ($line) { $current = $line.Substring(7) }
  }
  Say 'Minecraft servers in this AWS account:'
  foreach ($n in $names) { if ($n -eq $current) { Say "  $n   <- selected" } else { Say "  $n" } }
  Say 'Pick one with:  mc setup <name>'
}

function Cmd-Setup([string] $name) {
  Assert-SignedIn
  if (-not $name) {
    $names = Get-ServerNames
    if ($names.Count -eq 0) { Fail (No-ServersMessage) }
    if ($names.Count -gt 1) {
      Say 'This AWS account has more than one Minecraft server:'
      foreach ($n in $names) { Say "  $n" }
      Fail 'pick one with:  mc setup <name>'
    }
    $name = $names[0]
    Say "Found one server: $name"
  }
  $Script:Server = $name
  $text = Invoke-Aws -AllowFailure @('cloudformation', 'describe-stacks', '--stack-name', "Minecraft-$name",
    '--query', 'Stacks[0].Outputs[].[OutputKey,OutputValue]')
  if ($null -eq $text) {
    $names = @()
    try { $names = Get-ServerNames } catch [McError] { }
    if ($names.Count -gt 0) { Fail "there is no server called '$name'. Servers in this account: $($names -join ' ')" }
    Fail "there is no server called '$name', and no Minecraft servers were found in this AWS account. Are you signed in to the right account? Run:  aws login"
  }
  Out-Value ServerAddress | Out-Null
  Set-Content -Path $Script:ConfigFile -Value "server=$name"
  Say "OK: mc now controls '$name'. Try:  mc status"
}

function Get-ScheduleReport([string] $yaml) {
  $tmp = [System.IO.Path]::GetTempFileName()
  $payload = @{ validate = $yaml } | ConvertTo-Json -Compress
  Invoke-Aws @('lambda', 'invoke', '--function-name', (Out-Value ScheduleFunctionName), '--cli-binary-format', 'raw-in-base64-out',
    '--payload', $payload, $tmp) | Out-Null
  $r = Get-Content -Raw $tmp | ConvertFrom-Json
  Remove-Item $tmp -ErrorAction SilentlyContinue
  $r
}

function Test-ScheduleOrReport([string] $yaml) {
  $r = Get-ScheduleReport $yaml
  if (-not $r.valid) {
    Say 'The schedule has problems, so it was NOT saved:'
    foreach ($e in @($r.errors)) { Say "  - $e" }
    return $false
  }
  Say 'Looks good. Upcoming sessions:'
  foreach ($n in @(Prop $r 'nextSessions' | Select-Object -First 8)) { Say "  $n" }
  return $true
}

function Cmd-Status {
  Load-Server
  switch (Get-ServerState) {
    'RUNNING' {
      $h = Get-MinecraftHealth
      if ($h -eq 'HEALTHY') { Say 'Server:   RUNNING (ready to join)' } else { Say "Server:   STARTING ($(if ($h) { $h } else { 'booting' }))" }
    }
    'STARTING' { Say 'Server:   STARTING (machine booting)' }
    'STOPPING' { Say 'Server:   STOPPING (saving the final backup)' }
    default { Say 'Server:   STOPPED' }
  }
  Say "Address:  $(Out-Value ServerAddress)"
  Say "World:    $(Get-Param active-world)"
  $hold = if ((Get-Param hold-version) -eq 'true') { '  (automatic updates paused)' } else { '' }
  Say "Version:  $(Get-Param version)$hold"
  Say 'Next sessions:'
  try { foreach ($n in @((Get-ScheduleReport (Get-Param schedule)).nextSessions | Select-Object -First 5)) { Say "  $n" } } catch { }
}

function Invoke-Updater {
  Say 'Checking for a Minecraft update (backing up first if there is one)...'
  $net = "awsvpcConfiguration={subnets=[$(Out-Value PublicSubnetIds)],securityGroups=[$(Out-Value UpdaterSecurityGroupId)],assignPublicIp=ENABLED}"
  $task = Invoke-Aws @('ecs', 'run-task', '--cluster', (Out-Value ClusterName), '--launch-type', 'FARGATE',
    '--task-definition', (Out-Value UpdaterTaskDefinitionArn), '--network-configuration', $net, '--query', 'tasks[0].taskArn')
  Invoke-Aws @('ecs', 'wait', 'tasks-stopped', '--cluster', (Out-Value ClusterName), '--tasks', $task) | Out-Null
  $code = Invoke-Aws @('ecs', 'describe-tasks', '--cluster', (Out-Value ClusterName), '--tasks', $task, '--query', 'tasks[0].containers[0].exitCode')
  if ($code -ne '0') { Write-Warning "the update check failed (exit $code); starting on the current version. See: mc logs update" }
  Say "Version: $(Get-Param version)"
}

function Cmd-Start([string[]] $a) {
  Load-Server
  $state = Get-ServerState
  if ($state -eq 'RUNNING' -or $state -eq 'STARTING') { Say "The server is already running (or starting). Address: $(Out-Value ServerAddress)"; return }
  if ($state -eq 'STOPPING') {
    Say 'The last session is still saving. Waiting for it to finish first...'
    if (-not (Wait-Until { (Get-ServerState) -eq 'STOPPED' } 900)) { Fail 'the previous session is still stopping after 15 minutes. Check: mc status' }
    Say ''
  }
  if (@(Get-IpEntries).Count -eq 0) {
    Write-Warning 'IP filtering is on and no addresses are allowed, so nobody can connect yet. Use:  mc ips add <address> [name]'
  }
  if ($a -contains '--update') { Invoke-Updater }
  Invoke-Aws @('ecs', 'update-service', '--cluster', (Out-Value ClusterName), '--service', (Out-Value ServiceName), '--desired-count', '1') | Out-Null
  Say 'Starting... this usually takes 3-6 minutes.'
  if (Wait-Until { (Get-MinecraftHealth) -eq 'HEALTHY' } 900) { Say ''; Say "Ready! Players can join at: $(Out-Value ServerAddress)" }
  else { Write-Warning 'still not ready after 15 minutes. Check with:  mc status   or   mc logs' }
}

function Cmd-Stop {
  Load-Server
  $state = Get-ServerState
  if ($state -eq 'STOPPED') { Say 'The server is already stopped.'; return }
  $world = Get-Param active-world
  if ($state -eq 'STOPPING') { $since = (Get-Date).ToUniversalTime().AddMinutes(-20).ToString("yyyy-MM-dd'T'HH-mm-ss'Z'") }
  else {
    $since = Get-UtcStamp
    Invoke-Aws @('ecs', 'update-service', '--cluster', (Out-Value ClusterName), '--service', (Out-Value ServiceName), '--desired-count', '0') | Out-Null
  }
  Say 'Stopping: disconnecting players, saving and taking a final backup (usually 1-3 minutes)...'
  if (-not (Wait-Until { (Get-ServerState) -eq 'STOPPED' } 900)) {
    Fail 'still stopping after 15 minutes, so the final backup is not confirmed. Check: mc status   and   mc logs backup'
  }
  Say ''
  $key = Get-ShutdownSaveSince $world $since
  if ($key) { Say "Stopped. Final backup saved: $key" }
  else {
    Write-Warning "the server stopped, but no final backup was found for $world."
    Write-Warning 'Your newest backup is still there (see: mc backups). Up to 15 minutes of play may be missing. Check: mc logs backup'
    exit 1
  }
}

function Cmd-Schedule([string[]] $a) {
  Load-Server
  $sub = if ($a.Count -gt 0) { $a[0] } else { 'show' }
  switch ($sub) {
    'show' { Say (Get-Param schedule) }
    'check' {
      if ($a.Count -lt 2 -or -not (Test-Path $a[1])) { Fail 'usage: mc schedule check <file>' }
      if (-not (Test-ScheduleOrReport (Get-Content -Raw $a[1]))) { exit 1 }
    }
    'set' {
      if ($a.Count -lt 2 -or -not (Test-Path $a[1])) { Fail 'usage: mc schedule set <file>' }
      $yaml = Get-Content -Raw $a[1]
      if (-not (Test-ScheduleOrReport $yaml)) { exit 1 }
      Set-Param schedule $yaml
      Say "Saved. The server's start/stop times update within a minute."
    }
    'edit' {
      $tmp = Join-Path ([System.IO.Path]::GetTempPath()) "mc-schedule-$([guid]::NewGuid().ToString('N').Substring(0,8)).yaml"
      Set-Content -Path $tmp -Value (Get-Param schedule) -NoNewline
      $editor = EnvOr 'EDITOR' 'notepad'
      while ($true) {
        Start-Process -FilePath $editor -ArgumentList "`"$tmp`"" -Wait
        $yaml = Get-Content -Raw $tmp
        if (Test-ScheduleOrReport $yaml) {
          Set-Param schedule $yaml
          Say "Saved. The server's start/stop times update within a minute."
          Remove-Item $tmp; return
        }
        $again = Read-Host 'Edit again? [Y/n]'
        if ($again -match '^[Nn]') { Remove-Item $tmp; Fail 'schedule not changed' }
      }
    }
    default { Fail 'usage: mc schedule show|edit|check <file>|set <file>' }
  }
}

function Cmd-Players([string[]] $a) {
  Load-Server
  $sub = if ($a.Count -gt 0) { $a[0] } else { 'list' }
  $name = if ($a.Count -gt 1) { $a[1] } else { '' }
  $players = Get-Param whitelist; $ops = Get-Param ops
  switch ($sub) {
    'list' {
      Say 'Players who can join:'
      $list = @(Split-Names $players)
      if ($list.Count -eq 0) { Say '  (nobody yet: add someone with  mc players add <name>)' }
      foreach ($p in $list) { if (Has-Name $ops $p) { Say "  $p  (admin)" } else { Say "  $p" } }
    }
    'add' {
      if (-not (Test-Player $name)) { Fail "'$name' is not a Minecraft Java username (3-16 letters, digits, _)" }
      if (Has-Name $players $name) { Say "$name can already join."; return }
      Set-Param whitelist (Join-Names (@(Split-Names $players) + $name))
      $when = if (Test-Running) { 'They can join within a minute.' } else { 'They can join next time the server starts.' }
      Say "Added $name. $when"
    }
    'remove' {
      if (-not (Has-Name $players $name)) { Fail "$name is not on the list" }
      Set-Param whitelist (Join-Names @(Split-Names $players | Where-Object { $_ -ine $name }))
      if (Has-Name $ops $name) { Set-Param ops (Join-Names @(Split-Names $ops | Where-Object { $_ -ine $name })) }
      Say "Removed $name."
    }
    'op' {
      if (-not (Has-Name $players $name)) { Fail "add $name first:  mc players add $name" }
      if (Has-Name $ops $name) { Say "$name is already an admin."; return }
      Set-Param ops (Join-Names (@(Split-Names $ops) + $name))
      Say "$name is now an admin."
    }
    'deop' {
      if (-not (Has-Name $ops $name)) { Fail "$name is not an admin" }
      Set-Param ops (Join-Names @(Split-Names $ops | Where-Object { $_ -ine $name }))
      Say "$name is no longer an admin."
    }
    default { Fail 'usage: mc players [list|add|remove|op|deop] <name>' }
  }
}

function Cmd-World([string[]] $a) {
  Load-Server
  $sub = if ($a.Count -gt 0) { $a[0] } else { 'list' }
  $rest = if ($a.Count -gt 1) { $a[1..($a.Count - 1)] } else { @() }
  $bucket = Out-Value BackupBucketName
  switch ($sub) {
    'list' {
      $active = Get-Param active-world
      Say "Worlds on $($Script:Server):"
      Say ('  {0,-28} {1,-9} {2,-8} {3,-8} {4,-21} {5}' -f 'WORLD', 'MODE', 'CREATED', 'LAST', 'SEED', 'LAST PLAYED')
      $shown = $false
      foreach ($id in @(Get-WorldIds)) {
        $mark = ''
        if ($id -eq $active) { $mark = '  <- active'; $shown = $true }
        Say ('  ' + (Format-World $id) + $mark)
      }
      if (-not $shown) { Say ('  ' + (Format-World $active) + '  <- active (created on first start)') }
    }
    'new' {
      $name = if ($rest.Count -gt 0) { $rest[0] } else { '' }
      $version = ''; $mode = 'survival'; $seed = ''
      for ($i = 1; $i -lt $rest.Count; $i++) {
        switch ($rest[$i]) {
          '--survival' { $mode = 'survival' }
          '--creative' { $mode = 'creative' }
          '--seed' { $i++; if ($i -ge $rest.Count) { Fail '--seed needs a value' }; $seed = $rest[$i] }
          '--version' { $i++; if ($i -ge $rest.Count) { Fail '--version needs a value' }; $version = $rest[$i] }
          default { Fail "unknown option $($rest[$i]). usage: mc world new <name> [--survival|--creative] [--seed <seed>] [--version <v>]" }
        }
      }
      if (-not (Test-WorldName $name)) { Fail 'world name must be lowercase letters, digits or hyphens (max 24), e.g. survival' }
      if ($seed -and $seed -cnotmatch '\A[A-Za-z0-9 _.+-]{1,64}\z') { Fail 'seed can only use letters, digits, spaces and _ . + - (max 64)' }
      Assert-Stopped
      if (-not $version) { $version = Get-LatestRelease }
      if (-not $version) { Fail "couldn't look up the newest Minecraft version; pass one with --version 26.3" }
      $id = "$name-$version"
      if (Test-WorldExists $id) { Fail "world $id already exists. Load it with:  mc world load $id" }
      Set-Param new-world "$id|$mode|$seed"
      Set-Param active-world $id; Set-Param version $version; Set-Param hold-version 'false'; Set-Param restore-key 'latest'
      $shownSeed = if ($seed) { $seed } else { 'random' }
      Say "Created $id ($mode, seed: $shownSeed). It will be generated the next time the server starts (mc start)."
    }
    'load' {
      $id = if ($rest.Count -gt 0) { $rest[0] } else { '' }
      if ($id -cnotmatch '^[a-z][a-z0-9-]*-[0-9]+\.[0-9]+') { Fail 'usage: mc world load <world>   (see: mc world list)' }
      Assert-Stopped
      Set-ActiveWorld $id ($rest -contains '--upgrade')
    }
    'select' {
      Assert-Stopped
      $ids = @(Get-WorldIds)
      if ($ids.Count -eq 0) { Fail 'there are no saved worlds yet. Start the server once, or: mc world new <name>' }
      Say 'Worlds:'
      for ($i = 0; $i -lt $ids.Count; $i++) { Say "  $($i + 1)) $(Format-World $ids[$i])" }
      $n = Read-Choice 'Which world? (number, Enter to cancel)' $ids.Count
      if ($n -eq 0) { Fail 'cancelled' }
      $id = $ids[$n - 1]
      $saves = @(Get-Saves $id | Select-Object -First 20)
      $save = ''
      if ($saves.Count -gt 0) {
        Say "Saves of $id (newest first, times are UTC):"
        for ($i = 0; $i -lt $saves.Count; $i++) { Say "  $($i + 1)) $($saves[$i].Text)" }
        $n = Read-Choice 'Which save? (number, Enter for where you left off)' $saves.Count
        if ($n -gt 0) { $save = $saves[$n - 1].Key }
      }
      Set-ActiveWorld $id $false
      if ($save) { Set-Save $save }
    }
    'save' {
      $label = (($rest -join '-') -replace '[^A-Za-z0-9_-]', '')
      if ($label.Length -gt 40) { $label = $label.Substring(0, 40) }
      if (-not $label) { $label = 'manual' }
      $world = Get-Param active-world
      if (Test-Running) {
        Set-Param snapshot-request "$(Get-UtcStamp)|$label"
        Say 'Asked the server to take a backup...'
        if (Wait-Until { (Get-Param snapshot-request) -eq 'none' } 300) { Say "Saved a permanent backup of $world." }
        else { Fail 'the server did not confirm the backup within 5 minutes (see: mc logs backup)' }
      } else {
        $key = Prop (Get-WorldFile $world 'LATEST.json') 'key'
        if (-not $key) { Fail "$world has no backups yet (start the server once first)" }
        $version = ($key -split '_')[-1] -replace '\.tar\.gz$', ''
        $dest = "worlds/$($Script:Server)/$world/manual/$(Get-UtcStamp)_$version.tar.gz"
        Invoke-Aws @('s3api', 'copy-object', '--bucket', $bucket, '--copy-source', "$bucket/$key", '--key', $dest,
          '--tagging-directive', 'REPLACE', '--tagging', "snapshot-reason=manual&label=$label") | Out-Null
        Say "Saved a permanent copy of $world's latest backup: $dest"
      }
    }
    'delete' {
      $id = if ($rest.Count -gt 0) { $rest[0] } else { '' }
      if (-not $id) { Fail 'usage: mc world delete <world>' }
      if ($id -eq (Get-Param active-world)) { Fail "$id is the active world. Load or create another world first." }
      if (-not (Test-WorldExists $id)) { Fail "no world named $id" }
      Say "This deletes ALL backups of $id. Its newest backup stays in the trash for 30 days."
      $answer = Read-Host "Type $id to continue"
      if ($answer -ne $id) { Fail 'cancelled' }
      $key = Prop (Get-WorldFile $id 'LATEST.json') 'key'
      if ($key) {
        Invoke-Aws @('s3api', 'copy-object', '--bucket', $bucket, '--copy-source', "$bucket/$key",
          '--key', "worlds/$($Script:Server)/_trash/$id/$(($key -split '/')[-1])") | Out-Null
      }
      Invoke-Aws @('s3', 'rm', "s3://$bucket/$(WorldPrefix $id)", '--recursive', '--only-show-errors') | Out-Null
      Say "Deleted $id."
    }
    default { Fail 'usage: mc world list|select|new|load|save|delete' }
  }
}

function Cmd-Backups([string[]] $a) {
  Load-Server
  $world = if ($a.Count -gt 0) { $a[0] } else { Get-Param active-world }
  Say "Backups of $world (newest last):"
  $lines = Invoke-Aws @('s3', 'ls', "s3://$(Out-Value BackupBucketName)/$(WorldPrefix $world)", '--recursive')
  $found = $false
  foreach ($l in @($lines -split "`n" | Where-Object { $_ -match '\.tar\.gz$' })) {
    $p = $l -split '\s+'
    Say ('  {0} {1}  {2,6:N1} MB  {3}' -f $p[0], $p[1], ([double]$p[2] / 1MB), $p[3]); $found = $true
  }
  if (-not $found) { Say '  (none yet)' }
  Say 'Restore one with:  mc restore <the worlds/... key>'
}

function Cmd-Restore([string[]] $a) {
  Load-Server
  $key = if ($a.Count -gt 0) { $a[0] } else { '' }
  $valid = ($key -eq 'latest') -or (($key -like "worlds/$($Script:Server)/*.tar.gz") -and ($key -notmatch '\.\.'))
  if (-not $valid) { Fail 'usage: mc restore <key from: mc backups>   (or: mc restore latest)' }
  Assert-Stopped
  if ($key -ne 'latest') {
    $world = ($key -split '/')[2]
    if ($world -ne (Get-Param active-world)) { Fail "that backup belongs to $world. Load it first:  mc world load $world" }
  }
  if ($key -eq 'latest') {
    $last = Prop (Get-WorldFile (Get-Param active-world) 'WORLD.json') 'lastVersion'
    Set-Param restore-key 'latest'
    if ($last) { Set-Param version $last }
    Say 'OK. The next start (mc start) continues where you left off.'
  } else { Set-Save $key }
}

# One object per attempt, oldest first. Anchored to the server's own log lines so chat can't fake an entry.
function Get-Connections([int] $hours) {
  $since = [DateTimeOffset]::UtcNow.AddHours(-$hours).ToUnixTimeMilliseconds()
  $text = Invoke-Aws @('logs', 'filter-log-events', '--log-group-name', (Out-Value LogGroupName), '--log-stream-name-prefix', 'minecraft',
    '--start-time', "$since", '--filter-pattern', '?lost ?logged', '--query', 'events[].[timestamp,message]')
  foreach ($line in @($text -split "`n")) {
    if ($line -cnotmatch '^(\d+)\t.*\[Server thread/INFO\]: ([A-Za-z0-9_]{1,16}) ?[\[(]/([0-9.]+):\d+[\])] (.*)$') { continue }
    $ts = [long]$Matches[1]; $player = $Matches[2]; $ip = $Matches[3]; $what = $Matches[4]
    if ($what -clike 'logged in with entity id*') { $result = 'JOINED' }
    elseif ($what -cnotlike 'lost connection: *') { continue }
    elseif ($what -clike '*not white-listed*') { $result = 'REFUSED: not on the player list' }
    else { $result = 'FAILED: did not finish signing in (name not verified)' }
    [pscustomobject]@{ When = [DateTimeOffset]::FromUnixTimeMilliseconds($ts).LocalDateTime; Player = $player; Ip = $ip; Result = $result }
  }
}

function Get-IpEntries {
  $text = Invoke-Aws @('ec2', 'get-managed-prefix-list-entries', '--prefix-list-id', (Out-Value AllowedIpsListId), '--query', 'Entries[].[Cidr,Description]')
  foreach ($l in @($text -split "`n")) {
    $p = $l -split "`t", 2
    if ($p[0] -and $p[0] -ne 'None') { [pscustomobject]@{ Cidr = $p[0]; Name = $(if ($p.Count -gt 1) { $p[1] } else { '' }) } }
  }
}
function Edit-IpEntries([string[]] $change) {
  $v = Invoke-Aws @('ec2', 'describe-managed-prefix-lists', '--prefix-list-ids', (Out-Value AllowedIpsListId), '--query', 'PrefixLists[0].Version')
  Invoke-Aws (@('ec2', 'modify-managed-prefix-list', '--prefix-list-id', (Out-Value AllowedIpsListId), '--current-version', $v) + $change) | Out-Null
}

function Cmd-Connections([string[]] $a) {
  Load-Server
  $hours = if ($a.Count -gt 0) { $a[0] } else { '24' }
  if ($hours -notmatch '^[1-9][0-9]{0,2}$') { Fail 'usage: mc connections [hours]   (1-720)' }
  Say "Connection attempts in the last $hours hours:"
  $rows = @(Get-Connections ([int]$hours))
  if ($rows.Count -eq 0) { Say '  (none)' }
  foreach ($r in $rows) { Say ('  {0:yyyy-MM-dd HH:mm:ss}  {1,-16}  {2,-15}  {3}' -f $r.When, $r.Player, $r.Ip, $r.Result) }
  if (@(Get-IpEntries | Where-Object { $_.Cidr -eq '0.0.0.0/0' }).Count -eq 0) {
    Say "Note: IP filtering is on. Addresses that aren't allowed are blocked before they reach the server, so they can't appear here."
  }
}

function Cmd-Ips([string[]] $a) {
  Load-Server
  $sub = if ($a.Count -gt 0) { $a[0] } else { 'list' }
  $who = if ($a.Count -gt 1) { $a[1] } else { '' }
  $entries = @(Get-IpEntries)
  $open = @($entries | Where-Object { $_.Cidr -eq '0.0.0.0/0' }).Count -gt 0
  $others = @($entries | Where-Object { $_.Cidr -ne '0.0.0.0/0' })
  switch ($sub) {
    'list' {
      if ($open) { Say 'IP filtering is OFF: any address can reach the server (the player list still applies).' }
      else { Say 'IP filtering is ON: only these addresses can reach the server.' }
      Say 'Allowed addresses:'
      if ($others.Count -eq 0) { Say '  (none)' }
      foreach ($e in $others) { Say ('  {0,-18} {1}' -f $e.Cidr, $e.Name) }
    }
    'add' {
      $name = if ($a.Count -gt 2) { $a[2] } else { 'added by hand' }
      $octet = '(25[0-5]|2[0-4]\d|1?\d?\d)'
      if ($who -match "^$octet\.$octet\.$octet\.$octet`$") { $ip = $who }
      elseif (Test-Player $who) {
        $seen = @(Get-Connections 720 | Where-Object { $_.Player -ieq $who -and $_.Result -eq 'JOINED' })
        if ($seen.Count -eq 0) { Fail "$who hasn't joined in the last 30 days, so their address isn't known. Use the address: mc ips add 1.2.3.4 $who" }
        $ip = $seen[-1].Ip; $name = $who
      } else { Fail 'usage: mc ips add <address like 1.2.3.4> [name]   or   mc ips add <player>' }
      $name = $name -replace '[^A-Za-z0-9 _-]', ''
      if ($name.Length -gt 40) { $name = $name.Substring(0, 40) }
      if (@($others | Where-Object { $_.Cidr -eq "$ip/32" }).Count -gt 0) { Say "$ip is already allowed."; return }
      Edit-IpEntries @('--add-entries', "Cidr=$ip/32,Description=$name")
      Say "Allowed $ip ($name)."
      if ($open) { Say 'IP filtering is still off. Turn it on with:  mc ips on' }
    }
    'remove' {
      $doomed = @($others | Where-Object { $who -and ($_.Cidr -eq $who -or $_.Cidr -eq "$who/32" -or $_.Name -ieq $who) })
      if ($doomed.Count -eq 0) { Fail "$who is not in the allowed addresses (see: mc ips)" }
      if (-not $open -and $doomed.Count -ge $others.Count) { Fail 'that is the last allowed address, so nobody could connect. Turn filtering off first:  mc ips off' }
      Edit-IpEntries (@('--remove-entries') + @($doomed | ForEach-Object { "Cidr=$($_.Cidr)" }))
      Say "No longer allowed: $(@($doomed | ForEach-Object { $_.Cidr }) -join ' ')"
    }
    'on' {
      if (-not $open) { Say 'IP filtering is already on.'; return }
      if ($others.Count -eq 0) { Fail 'no addresses are allowed yet, so nobody could connect. Add some first:  mc ips add <address|player>' }
      Edit-IpEntries @('--remove-entries', 'Cidr=0.0.0.0/0')
      Say "IP filtering is ON. Only the addresses in 'mc ips' can connect. If someone's home address changes, add the new one."
    }
    'off' {
      if ($open) { Say 'IP filtering is already off.'; return }
      Edit-IpEntries @('--add-entries', 'Cidr=0.0.0.0/0,Description=everyone')
      Say 'IP filtering is OFF. Any address can reach the server; the player list still decides who gets in.'
    }
    default { Fail 'usage: mc ips [list|add|remove|on|off]' }
  }
}

function Cmd-Version([string[]] $a) {
  Load-Server
  $sub = if ($a.Count -gt 0) { $a[0] } else { 'show' }
  switch ($sub) {
    'show' {
      Say "Minecraft version: $(Get-Param version)"
      $state = if ((Get-Param hold-version) -eq 'true') { 'paused' } else { 'on (checked ~20 minutes before each scheduled session)' }
      Say "Automatic updates: $state"
      $latest = Get-LatestRelease
      if ($latest) { Say "Newest release:    $latest" }
    }
    'hold' {
      $mode = if ($a.Count -gt 1) { $a[1] } else { '' }
      switch ($mode) {
        'on' { Set-Param hold-version 'true'; Say 'Automatic updates paused.' }
        'off' { Set-Param hold-version 'false'; Say 'Automatic updates resumed.' }
        default { Fail 'usage: mc version hold on|off' }
      }
    }
    default { Fail 'usage: mc version [hold on|off]' }
  }
}

function Cmd-Logs([string[]] $a) {
  Load-Server
  $prefix = if ($a.Count -gt 0) { $a[0] } else { 'minecraft' }
  & $Script:AwsCli --region $Script:Region logs tail (Out-Value LogGroupName) --follow --since 30m --log-stream-name-prefix $prefix
}

function Cmd-Deploy {
  Load-Server
  Assert-Stopped
  if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { Fail 'Docker is needed to deploy (install Docker Desktop and start it)' }
  $cdk = Join-Path $PSScriptRoot '..\src\CDK'
  if (-not (Test-Path $cdk)) { Fail 'deploy must be run from the project folder (src\CDK not found)' }
  Push-Location $cdk
  try { npm ci --silent; npx cdk deploy } finally { Pop-Location }
}

# --------------------------------------------------------------------------------------------------- main

$rest = New-Object System.Collections.Generic.List[string]
$i = 0
$argv = @($Arguments | Where-Object { $null -ne $_ })
while ($i -lt $argv.Count) {
  if ($argv[$i] -eq '--server' -and $i + 1 -lt $argv.Count) { $Script:Server = $argv[$i + 1]; $i += 2; continue }
  $rest.Add($argv[$i]); $i++
}
$cmd = if ($rest.Count -gt 0) { $rest[0] } else { 'help' }
$cmdArgs = if ($rest.Count -gt 1) { [string[]]$rest.GetRange(1, $rest.Count - 1) } else { [string[]]@() }

try {
  switch ($cmd) {
    { $_ -in 'help', '-h', '--help' } { Cmd-Help }
    'setup' { Cmd-Setup $(if ($cmdArgs.Count -gt 0) { $cmdArgs[0] } else { '' }) }
    { $_ -in 'servers', 'server' } { Cmd-Servers }
    'status' { Cmd-Status }
    'address' { Load-Server; Say (Out-Value ServerAddress) }
    'start' { Cmd-Start $cmdArgs }
    'stop' { Cmd-Stop }
    'schedule' { Cmd-Schedule $cmdArgs }
    { $_ -in 'players', 'player' } { Cmd-Players $cmdArgs }
    { $_ -in 'world', 'worlds' } { Cmd-World $cmdArgs }
    'connections' { Cmd-Connections $cmdArgs }
    { $_ -in 'ips', 'ip' } { Cmd-Ips $cmdArgs }
    'backups' { Cmd-Backups $cmdArgs }
    'restore' { Cmd-Restore $cmdArgs }
    'version' { Cmd-Version $cmdArgs }
    'logs' { Cmd-Logs $cmdArgs }
    'deploy' { Cmd-Deploy }
    default { [Console]::Error.WriteLine("Unknown command: $cmd"); [Console]::Error.WriteLine(''); [Console]::Error.WriteLine((Cmd-Help)); exit 64 }
  }
} catch [McError] {
  [Console]::Error.WriteLine("Error: $($_.Exception.Message)")
  exit 1
}
