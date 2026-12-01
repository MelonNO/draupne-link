<#
.SYNOPSIS
  Starts, stops, restarts the rover program's service on the Pi, shows its status, or goes back to the release before.
.PARAMETER Pi
  <user>@<address> of the Pi.
.PARAMETER Action
  start | stop | restart | status | rollback
  status: the service, the installed builds, the last 20 log lines; exit 3 when it is not running.
  rollback: back to the previous release (install.sh --rollback) and restarted.
  The install's mode is found on the Pi: user mode uses systemctl --user / journalctl --user and no sudo; system mode
  uses sudo -n to change the service.
.PARAMETER AskSudo
  System mode, sudo asks for a password and someone is there to type it: a terminal (ssh -t).
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File tools\rover\pi-service.ps1 -Pi <user>@<pi> -Action restart
#>
param(
    [Parameter(Mandatory = $true)][string]$Pi,
    [Parameter(Mandatory = $true)][ValidateSet('start', 'stop', 'restart', 'status', 'rollback')][string]$Action,
    [string]$Key,
    [int]$Port = 0,
    [switch]$AskSudo
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'rover-common.ps1')
try {
    $target = Get-RoverTarget $Pi
    $ssh = Find-RoverTool 'ssh'
    $opts = Get-RoverSshOptions -Key $Key -Port $Port
    # (on the Pi: M, U, R, rsc, rlog from rover-common.ps1's prelude; no double quotes)
    $status = 'echo mode: $M; systemctl $U --no-pager --lines=0 status draupne-rover; ' +
        'echo; echo current: $(readlink $R/current 2>/dev/null); echo previous: $(readlink $R/previous 2>/dev/null); ' +
        'echo; rlog -n 20 --no-pager -o short-iso; ' +
        'echo; if systemctl $U is-active --quiet draupne-rover; then echo RUNNING; else echo NOT RUNNING; exit 3; fi'
    switch ($Action) {
        'status' { $remote = $status }
        'rollback' { $remote = 'if [ $M = user ]; then bash $R/current/install.sh --user-mode --rollback; else sudo -n bash $R/current/install.sh --rollback; fi' }
        'stop' { $remote = 'rsc stop draupne-rover && systemctl $U --no-pager --lines=0 status draupne-rover; systemctl $U is-active --quiet draupne-rover && exit 1; exit 0' }
        default { $remote = "rsc $Action draupne-rover && sleep 3 && { $status; }" }
    }
    $remote = $RoverPiPrelude + $remote
    if ($AskSudo) {
        $remote = $remote.Replace('sudo -n ', 'sudo ')
        $opts = @('-t') + $opts
    }
    $sshArgs = $opts + @($target.Ssh, $remote)
    & $ssh @sshArgs
    $rc = $LASTEXITCODE
    if ($rc -eq 4) { throw "no draupne-rover service on the Pi (neither user nor system mode): deploy first" }
    if ($rc -eq 3) { Write-Host "draupne-rover is NOT running" -ForegroundColor Yellow; exit 3 }
    if ($rc -ne 0) { throw "failed on the Pi (exit $rc) - see the lines above" }
    exit 0
} catch {
    Write-Host "FAILED: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
