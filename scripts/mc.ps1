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
  if (-not $Script:Server) { Fail 'no server selected. Run:  mc setup <server-name>   (the serverName from server.yaml)' }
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
function Test-Running { $c = Get-ServiceCounts; ($c.Desired + $c.Running + $c.Pending) -gt 0 }
function Assert-Stopped { if (Test-Running) { Fail 'the server is running. Stop it first with:  mc stop' } }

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

  mc setup <server-name>         remember which server these commands control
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

  mc world list                  all worlds on this server
  mc world new <name>            start a fresh world on the newest Minecraft version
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

function Cmd-Setup([string] $name) {
  if (-not $name) { Fail 'usage: mc setup <server-name>' }
  $Script:Server = $name
  if ($null -eq (Invoke-Aws -AllowFailure @('sts', 'get-caller-identity', '--query', 'Account'))) { Fail 'you are not signed in to AWS. Run:  aws login' }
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
  $c = Get-ServiceCounts
  if ($c.Running -gt 0) {
    $h = Get-MinecraftHealth
    if ($h -eq 'HEALTHY') { Say 'Server:   RUNNING (ready to join)' } else { Say "Server:   STARTING ($(if ($h) { $h } else { 'booting' }))" }
  } elseif (($c.Desired + $c.Pending) -gt 0) { Say 'Server:   STARTING (machine booting)' } else { Say 'Server:   STOPPED' }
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
  if (Test-Running) { Say "The server is already running (or starting). Address: $(Out-Value ServerAddress)"; return }
  if ($a -contains '--update') { Invoke-Updater }
  Invoke-Aws @('ecs', 'update-service', '--cluster', (Out-Value ClusterName), '--service', (Out-Value ServiceName), '--desired-count', '1') | Out-Null
  Say 'Starting... this usually takes 3-6 minutes.'
  if (Wait-Until { (Get-MinecraftHealth) -eq 'HEALTHY' } 900) { Say ''; Say "Ready! Players can join at: $(Out-Value ServerAddress)" }
  else { Write-Warning 'still not ready after 15 minutes. Check with:  mc status   or   mc logs' }
}

function Cmd-Stop {
  Load-Server
  if (-not (Test-Running)) { Say 'The server is already stopped.'; return }
  Invoke-Aws @('ecs', 'update-service', '--cluster', (Out-Value ClusterName), '--service', (Out-Value ServiceName), '--desired-count', '0') | Out-Null
  Say 'Stopping (saving and taking a final backup)...'
  if (Wait-Until { -not (Test-Running) } 900) { Say ''; Say 'Stopped. The world is backed up.' }
  else { Write-Warning 'still stopping after 15 minutes. Check with:  mc status' }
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
      Say ('  {0,-28} {1,-10} {2,-10} {3}' -f 'WORLD', 'CREATED', 'LAST', 'LAST PLAYED')
      $prefixes = Invoke-Aws @('s3api', 'list-objects-v2', '--bucket', $bucket, '--prefix', "worlds/$($Script:Server)/", '--delimiter', '/',
        '--query', 'CommonPrefixes[].Prefix')
      $shown = $false
      foreach ($pfx in @($prefixes -split "\s+" | Where-Object { $_ -and $_ -ne 'None' })) {
        $id = ($pfx.TrimEnd('/') -split '/')[-1]
        if ($id.StartsWith('_')) { continue }
        $m = Get-WorldFile $id 'WORLD.json'
        $created = Prop $m 'createdVersion'; $last = Prop $m 'lastVersion'; $played = Prop $m 'lastPlayedAt'
        $mark = if ($id -eq $active) { '  <- active' } else { '' }
        Say (('  {0,-28} {1,-10} {2,-10} {3}' -f $id, $(if ($created) { $created } else { '-' }), $(if ($last) { $last } else { '-' }), $(if ($played) { $played } else { 'never' })) + $mark)
        $shown = $true
      }
      if (-not $shown) { Say ('  {0,-28} {1,-10} {2,-10} {3}' -f $active, '-', '-', 'never  <- active (created on first start)') }
    }
    'new' {
      $name = if ($rest.Count -gt 0) { $rest[0] } else { '' }
      $version = if ($rest.Count -gt 2 -and $rest[1] -eq '--version') { $rest[2] } else { '' }
      if (-not (Test-WorldName $name)) { Fail 'world name must be lowercase letters, digits or hyphens (max 24), e.g. survival' }
      Assert-Stopped
      if (-not $version) { $version = Get-LatestRelease }
      if (-not $version) { Fail "couldn't look up the newest Minecraft version; pass one with --version 26.3" }
      $id = "$name-$version"
      if (Test-WorldExists $id) { Fail "world $id already exists. Load it with:  mc world load $id" }
      Set-Param active-world $id; Set-Param version $version; Set-Param hold-version 'false'; Set-Param restore-key 'latest'
      Say "Created $id. It will be generated the next time the server starts (mc start)."
    }
    'load' {
      $id = if ($rest.Count -gt 0) { $rest[0] } else { '' }
      if ($id -cnotmatch '^[a-z][a-z0-9-]*-[0-9]+\.[0-9]+') { Fail 'usage: mc world load <world>   (see: mc world list)' }
      Assert-Stopped
      if (-not (Test-WorldExists $id)) { Fail "no world named $id (see: mc world list)" }
      $last = Prop (Get-WorldFile $id 'WORLD.json') 'lastVersion'
      if (-not $last) { $last = ($id -split '-')[-1] }
      Set-Param active-world $id; Set-Param restore-key 'latest'
      if ($rest -contains '--upgrade') {
        Set-Param hold-version 'false'
        Say "Loaded $id. It will be upgraded to the newest Minecraft version when the next update check runs."
        Say 'Upgrading is one-way: a backup of the old version is kept in its pre-update backups.'
      } else {
        Set-Param version $last; Set-Param hold-version 'true'
        Say "Loaded $id on Minecraft $last. Automatic updates are paused while it is active (mc version hold off to resume)."
      }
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
    default { Fail 'usage: mc world list|new|load|save|delete' }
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
  Set-Param restore-key $key
  Say "OK. The next start (mc start) will restore: $key"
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
    'status' { Cmd-Status }
    'address' { Load-Server; Say (Out-Value ServerAddress) }
    'start' { Cmd-Start $cmdArgs }
    'stop' { Cmd-Stop }
    'schedule' { Cmd-Schedule $cmdArgs }
    { $_ -in 'players', 'player' } { Cmd-Players $cmdArgs }
    { $_ -in 'world', 'worlds' } { Cmd-World $cmdArgs }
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
