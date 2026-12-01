<#
.SYNOPSIS
  Gives the rover program on the Pi the pilot's link key: key=... in rover.properties in its state folder
  (/var/lib/draupne-rover, or ~/draupne-rover/state in user mode - found on the Pi).

.DESCRIPTION
  The key is taken from this PC's DRAUPNE Link settings (key= in %APPDATA%\DraupneLink\draupne-link.properties) or
  from -Settings, and sent over ssh on its standard input - never on a command line, never printed. On the Pi only
  the key line of rover.properties is replaced (the file stays readable by the service user only); then the service
  is restarted when sudo needs no password (else: pi-service.ps1 -Action restart).

.PARAMETER Pi
  <user>@<address> of the Pi - the user the service runs as (it owns /var/lib/draupne-rover).
.PARAMETER Key
  A private key file for ssh (as in deploy.ps1) - not the link key.
.PARAMETER Settings
  Another DRAUPNE Link settings file to take the key from (for example the ROVER TEST copy's:
  %LOCALAPPDATA%\DraupneRoverTest\DraupneLink\draupne-link.properties).

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File tools\rover\pi-linkkey.ps1 -Pi <user>@<pi>
#>
param(
    [Parameter(Mandatory = $true)][string]$Pi,
    [string]$Settings = (Join-Path $env:APPDATA 'DraupneLink\draupne-link.properties'),
    [string]$Key,
    [int]$Port = 0
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'rover-common.ps1')
try {
    $target = Get-RoverTarget $Pi
    $ssh = Find-RoverTool 'ssh'
    $opts = Get-RoverSshOptions -Key $Key -Port $Port
    if (-not (Test-Path $Settings)) { throw "no settings file $Settings" }
    $linkKey = $null
    foreach ($line in Get-Content $Settings) {
        if ($line -match '^\s*key\s*[=:]\s*(\S+)\s*$') { $linkKey = $Matches[1] }
    }
    if (-not $linkKey) { throw "no key= in $Settings - set up the link on the PC first" }
    if ($linkKey -notmatch '^[\x21-\x7e]+$') { throw "the key in $Settings has characters this script does not pass on" }
    Write-Host "Sending the link key from $Settings ($($linkKey.Length) characters) to $($target.Ssh)"

    # (no double quotes: Windows PowerShell 5.1 does not pass them on to ssh intact; on the Pi M, ST and rsc come from
    # rover-common.ps1's prelude - the state folder of the user or the system mode)
    $remote = $RoverPiPrelude + 'set -e; umask 077; f=$ST/rover.properties; ' +
        'test -d $ST || { echo NOSTATE; exit 5; }; ' +
        't=$(mktemp $ST/.rover.properties.XXXXXX); ' +
        '{ grep -v -E ''^[[:space:]]*key[[:space:]]*[=:]'' $f 2>/dev/null || true; head -n 1 | tr -d ''\r'' | sed ''s/^\xEF\xBB\xBF//''; } > $t; ' +
        'chmod 600 $t; mv -f $t $f; echo KEYSET; ' +
        'if [ $M = user ] || sudo -n true 2>/dev/null; then rsc restart draupne-rover && echo RESTARTED || true; fi'
    $sshArgs = $opts + @($target.Ssh, $remote)
    # plain ASCII down the pipe (a profile's UTF-8 $OutputEncoding would put a BOM before "key="; the Pi strips one too)
    $OutputEncoding = New-Object System.Text.ASCIIEncoding
    $answer = "key=$linkKey" | & $ssh @sshArgs
    $rc = $LASTEXITCODE
    if ($answer -contains 'NOTINSTALLED' -or $answer -contains 'NOSTATE') { throw "no draupne-rover install on the Pi (user or system mode): deploy first" }
    if ($rc -ne 0 -or -not ($answer -contains 'KEYSET')) { throw "could not write the key on the Pi (exit $rc) - is $($target.User) the service user?" }
    if ($answer -contains 'RESTARTED') { Write-Host "Key set, draupne-rover restarted." -ForegroundColor Green }
    else { Write-Host "Key set. Restart the service: tools\rover\pi-service.ps1 -Pi $Pi -Action restart" -ForegroundColor Yellow }
    exit 0
} catch {
    Write-Host "FAILED: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
