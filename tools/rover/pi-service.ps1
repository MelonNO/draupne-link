<#
.SYNOPSIS
  Starts, stops, restarts the rover program's service on the Pi, shows its status, or goes back to the release before.
.PARAMETER Pi
  <user>@<address> of the Pi.
.PARAMETER Action
  start | stop | restart | status | rollback
  status: the service, the installed builds, the last 20 log lines; exit 3 when it is not running.
  rollback: back to the previous release (install.sh --rollback) and restarted.
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File tools\rover\pi-service.ps1 -Pi <user>@<pi> -Action restart
#>
param(
    [Parameter(Mandatory = $true)][string]$Pi,
    [Parameter(Mandatory = $true)][ValidateSet('start', 'stop', 'restart', 'status', 'rollback')][string]$Action,
    [string]$Key,
    [int]$Port = 0,
    [switch]$AskSudo # sudo on the Pi asks for a password: a terminal so it can be typed
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'rover-common.ps1')
try {
    $target = Get-RoverTarget $Pi
    $ssh = Find-RoverTool 'ssh'
    $opts = Get-RoverSshOptions -Key $Key -Port $Port
    $status = 'systemctl --no-pager --lines=0 status draupne-rover; ' +
        'echo; echo current: $(readlink /opt/draupne-rover/current 2>/dev/null); echo previous: $(readlink /opt/draupne-rover/previous 2>/dev/null); ' +
        'echo; if sudo -n true 2>/dev/null; then J=sudo; else J=; fi; $J journalctl -u draupne-rover -n 20 --no-pager -o short-iso; ' +
        'echo; if systemctl is-active --quiet draupne-rover; then echo RUNNING; else echo NOT RUNNING; exit 3; fi'
    switch ($Action) {
        'status' { $remote = $status }
        'rollback' { $remote = 'sudo -n bash /opt/draupne-rover/current/install.sh --rollback' }
        'stop' { $remote = 'sudo -n systemctl stop draupne-rover && systemctl --no-pager --lines=0 status draupne-rover; systemctl is-active --quiet draupne-rover && exit 1; exit 0' }
        default { $remote = "sudo -n systemctl $Action draupne-rover && sleep 3 && { $status; }" }
    }
    if ($AskSudo) {
        $remote = $remote.Replace('sudo -n ', 'sudo ')
        $opts = @('-t') + $opts
    }
    $sshArgs = $opts + @($target.Ssh, $remote)
    & $ssh @sshArgs
    $rc = $LASTEXITCODE
    if ($rc -eq 3) { Write-Host "draupne-rover is NOT running" -ForegroundColor Yellow; exit 3 }
    if ($rc -ne 0) { throw "failed on the Pi (exit $rc) - see the lines above" }
    exit 0
} catch {
    Write-Host "FAILED: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
