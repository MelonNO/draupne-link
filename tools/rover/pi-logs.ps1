<#
.SYNOPSIS
  The rover program's log on the Pi (journalctl -u draupne-rover), over ssh.
.PARAMETER Pi
  <user>@<address> of the Pi.
.PARAMETER Lines
  How many of the last lines (default 200).
.PARAMETER Follow
  Keeps printing new lines until Ctrl+C.
.PARAMETER Boot
  Only this boot's lines (since the Pi last started).
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File tools\rover\pi-logs.ps1 -Pi <user>@<pi> -Follow
#>
param(
    [Parameter(Mandatory = $true)][string]$Pi,
    [string]$Key,
    [int]$Port = 0,
    [int]$Lines = 200,
    [switch]$Follow,
    [switch]$Boot
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'rover-common.ps1')
try {
    $target = Get-RoverTarget $Pi
    $ssh = Find-RoverTool 'ssh'
    $opts = Get-RoverSshOptions -Key $Key -Port $Port
    if ($Lines -lt 1) { $Lines = 200 }
    # rlog (rover-common.ps1's prelude): the user journal in user mode, else the system journal (sudo when it asks for
    # no password, else the groups adm / systemd-journal)
    $j = "-n $Lines --no-pager -o short-iso"
    if ($Boot) { $j += ' -b' }
    if ($Follow) { $j += ' -f' }
    $remote = $RoverPiPrelude + "echo -- draupne-rover, `$M mode; rlog $j"
    if ($Follow) { $opts = @('-t') + $opts } # Ctrl+C then ends journalctl on the Pi too
    $sshArgs = $opts + @($target.Ssh, $remote)
    & $ssh @sshArgs
    if ($LASTEXITCODE -eq 4) { throw "no draupne-rover service on the Pi (neither user nor system mode): deploy first" }
    if ($LASTEXITCODE -ne 0 -and -not $Follow) { throw "ssh or journalctl failed (exit $LASTEXITCODE)" }
    exit 0
} catch {
    Write-Host "FAILED: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
