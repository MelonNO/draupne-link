<#
.SYNOPSIS
  One simulated rover (ArduRover SITL) on this PC, loaded with the real Pixhawk's values, for trying the Pi program and
  DRAUPNE Link against it.

.DESCRIPTION
  rover-sitl.ps1 start [-Instance 40]   starts it in the background and prints its MAVLink endpoints
  rover-sitl.ps1 stop  [-Instance 40]   stops it (only the processes this script started)
  rover-sitl.ps1 status [-Instance 40]  says whether it runs and where

  Needs ArduPilot's Windows SITL build of Rover (firmware.ardupilot.org/Tools/MissionPlanner/sitl/RoverStable:
  ArduRover.elf and its Cygwin DLLs) in %LOCALAPPDATA%\DraupneRover\sitl\rover, or DRAUPNE_ROVER_SITL. Instance n uses
  TCP 5760+10n (held by the starter), 5762+10n (SERIAL1) and 5763+10n (SERIAL2): instance 40 is 6160 / 6162 / 6163,
  away from the Copter SITL lab (instances 0 - 33). The run folder is %LOCALAPPDATA%\DraupneRover\sitl\rover\run<n>.
  The vehicle's parameters are wiped on every start. See docs/rover/SITL-FINDINGS.md.
#>
param(
    [Parameter(Position = 0)][ValidateSet('start', 'stop', 'status')][string]$Action = 'status',
    [int]$Instance = 40
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$home_ = $(if ($env:DRAUPNE_ROVER_SITL) { $env:DRAUPNE_ROVER_SITL } else { Join-Path $env:LOCALAPPDATA 'DraupneRover\sitl\rover' })
$run = Join-Path $home_ "run$Instance"
$endpoints = Join-Path $run 'endpoints.txt'
$runnerPid = Join-Path $run 'runner.pid'
$sitlPid = Join-Path $run 'pid.txt'
$console = 5760 + 10 * $Instance

function Test-Port([int]$port) {
    $c = New-Object System.Net.Sockets.TcpClient
    try {
        $a = $c.BeginConnect('127.0.0.1', $port, $null, $null)
        return ($a.AsyncWaitHandle.WaitOne(300) -and $c.Connected)
    } catch { return $false } finally { $c.Close() }
}

function Get-OwnProcess([string]$pidFile, [string]$name) {
    if (-not (Test-Path $pidFile)) { return $null }
    $id = [int](Get-Content $pidFile -TotalCount 1)
    $p = Get-Process -Id $id -ErrorAction SilentlyContinue
    if ($p -and ($name -eq '' -or $p.ProcessName -eq $name)) { return $p }
    return $null
}

switch ($Action) {
    'start' {
        if (-not (Test-Path (Join-Path $home_ 'ArduRover.elf'))) { throw "ArduRover SITL not installed in $home_ (see this script's help)" }
        if (Test-Port $console) { throw "TCP $console is in use: instance $Instance runs already (rover-sitl.ps1 status), or pick another -Instance" }
        New-Item -ItemType Directory -Force $run | Out-Null
        Remove-Item -Force -ErrorAction SilentlyContinue $endpoints, (Join-Path $run 'stop')
        $log = Join-Path $run 'runner.log'
        $p = Start-Process -FilePath (Join-Path $repo 'gradlew.bat') -WorkingDirectory $repo -WindowStyle Hidden -PassThru `
            -ArgumentList @('roverSitlRun', "-Pinstance=$Instance", '--offline', '--console=plain', '-q') `
            -RedirectStandardOutput $log -RedirectStandardError (Join-Path $run 'runner.err')
        Set-Content -Encoding ascii $runnerPid $p.Id
        $until = (Get-Date).AddSeconds(180)
        while (-not (Test-Path $endpoints) -and (Get-Date) -lt $until -and -not $p.HasExited) { Start-Sleep -Milliseconds 500 }
        if (-not (Test-Path $endpoints)) {
            Get-Content $log -ErrorAction SilentlyContinue | Select-Object -Last 20
            throw "the simulated rover did not come up (see $log)"
        }
        Get-Content $endpoints
    }
    'stop' {
        if (Test-Path $run) { Set-Content -Encoding ascii (Join-Path $run 'stop') 'stop' }
        $until = (Get-Date).AddSeconds(15)
        while ((Test-Path $endpoints) -and (Get-Date) -lt $until) { Start-Sleep -Milliseconds 250 }
        Start-Sleep -Seconds 1
        # what is left of what this script started, and nothing else: the SITL process by its recorded id and name,
        # then the gradle client it started
        $s = Get-OwnProcess $sitlPid 'ArduRover'
        if ($s) { Stop-Process -Id $s.Id -Force; "stopped ArduRover SITL pid $($s.Id)" }
        $r = Get-OwnProcess $runnerPid ''
        if ($r) { $r.WaitForExit(10000) | Out-Null; if (-not $r.HasExited) { Stop-Process -Id $r.Id -Force } }
        Remove-Item -Force -ErrorAction SilentlyContinue $runnerPid, (Join-Path $run 'stop')
        "instance $Instance stopped"
    }
    'status' {
        if ((Test-Path $endpoints) -and (Test-Port $console)) { Get-Content $endpoints }
        elseif (Test-Port $console) { "TCP $console answers, but not a rover this script started" }
        else { "instance $Instance not running" }
    }
}
