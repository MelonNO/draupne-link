<#
.SYNOPSIS
  Builds the rover's Pi program and installs it on the Pi: copies the archive with scp, runs install.sh over ssh.

.DESCRIPTION
  Needs key login to the Pi (no password: BatchMode). With sudo without a password on the Pi: the system install
  (/opt, /etc, a system service). When sudo asks for a password: by itself the USER MODE (~/draupne-rover, the login
  user's own service, nothing as root) - one line says so. Exits non-zero on any failure. docs/rover/PI-INSTALL.md.

  Steps: gradlew roverBundle (and roverJre with -WithJre); a check of the Pi (ssh, sudo, its machine type, which
  Java runtime it already has); scp to ~/draupne-rover-upload on the Pi; sudo install.sh there; the service's status
  and last log lines are printed by install.sh. The upload folder is removed after a good install, kept after a bad one.

.PARAMETER Pi
  <user>@<address> of the Pi (its Tailscale name or address). The user is also the user the service runs as.
.PARAMETER Key
  A private key file for ssh (default: ssh's own, ~/.ssh/id_*).
.PARAMETER WithJre
  Also sends the bundled Temurin Java runtime (50 MB) - only when the Pi cannot get openjdk-21-jre-headless from apt.
  Not sent again when the Pi already has that version.
.PARAMETER NoJre
  Never sends the Java runtime (the default already sends none; kept so older notes still work).
.PARAMETER NoBuild
  Sends what build\rover already holds.
.PARAMETER Port
  The Pi's ssh port when not 22.
.PARAMETER DryRun
  Prints the commands and runs install.sh with --dry-run on the Pi: it says what it would do and changes nothing
  (the archive is still copied to ~/draupne-rover-upload, which is removed again afterwards).
.PARAMETER AskSudo
  sudo on the Pi asks for a password and someone is there to type it: the system install with a terminal (ssh -t).
.PARAMETER UserMode
  The user mode even where sudo works: the login user's own service, nothing as root (install.sh --user-mode).
  Without -AskSudo it is also what happens by itself when sudo on the Pi asks for a password.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File tools\rover\deploy.ps1 -Pi <user>@<pi>
#>
param(
    [Parameter(Mandatory = $true)][string]$Pi,
    [string]$Key,
    [switch]$WithJre,
    [switch]$NoJre,
    [switch]$NoBuild,
    [int]$Port = 0,
    [switch]$DryRun,
    [switch]$AskSudo,
    [switch]$UserMode
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'rover-common.ps1')

$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$out = Join-Path $repo 'build\rover'
$sendJre = $WithJre -and -not $NoJre

try {
    $target = Get-RoverTarget $Pi
    $ssh = Find-RoverTool 'ssh'
    $scp = Find-RoverTool 'scp'
    $sshOpts = Get-RoverSshOptions -Key $Key -Port $Port
    $scpOpts = Get-RoverSshOptions -Key $Key -Port $Port -ForScp

    # ---- 1. build
    if (-not $NoBuild) {
        $tasks = @('roverBundle')
        if ($sendJre) { $tasks += 'roverJre' }
        Write-RoverStep "Building: gradlew $($tasks -join ' ')"
        & (Join-Path $repo 'gradlew.bat') -p $repo @tasks --console=plain -q
        if ($LASTEXITCODE -ne 0) { throw "the build failed (gradlew exit $LASTEXITCODE)" }
    }
    $propsFile = Join-Path $out 'bundle.properties'
    if (-not (Test-Path $propsFile)) { throw "no $propsFile - build first (without -NoBuild)" }
    $props = @{}
    foreach ($line in Get-Content $propsFile) { if ($line -match '^([^=]+)=(.*)$') { $props[$Matches[1]] = $Matches[2] } }
    $program = Join-Path $out $props['program']
    $jre = Join-Path $out $props['jre']
    $install = Join-Path $out ("stage\" + ($props['program'] -replace '\.tar\.gz$', '') + "\install.sh")
    foreach ($f in @($program, $install) + $(if ($sendJre) { @($jre) } else { @() })) {
        if (-not (Test-Path $f)) { throw "missing $f" }
    }
    $jreVersion = (Get-Content (Join-Path (Split-Path $install) 'VERSION') | Where-Object { $_ -like 'JRE_VERSION=*' }) -replace '^JRE_VERSION=', ''
    Write-Host ("Program: {0} ({1:N1} MB), build {2}" -f $props['program'], ((Get-Item $program).Length / 1MB), $props['build'])

    # ---- 2. the Pi: reachable, sudo without a password, its machine, its Java runtime
    Write-RoverStep "Checking $($target.Ssh)"
    # (no double quotes in commands for the Pi: Windows PowerShell 5.1 does not pass them on to ssh intact)
    $sudo = if ($AskSudo) { 'sudo' } else { 'sudo -n' }
    $check = 'set -e; if sudo -n true 2>/dev/null; then echo SUDO=yes; else echo SUDO=no; fi; ' +
        'echo ARCH=$(uname -m); ' +
        'echo JRES=$(sed -n s/^VERSION=//p /opt/draupne-rover/jre/.draupne-jre 2>/dev/null); ' +
        'echo JREU=$(sed -n s/^VERSION=//p ~/draupne-rover/jre/.draupne-jre 2>/dev/null); ' +
        'echo JAVA=$(command -v java >/dev/null && java -version 2>&1 | head -n 1); ' +
        'echo CURRENTS=$(readlink /opt/draupne-rover/current 2>/dev/null); ' +
        'echo CURRENTU=$(readlink ~/draupne-rover/current 2>/dev/null); ' +
        'mkdir -p ~/draupne-rover-upload'
    $sshArgs = $sshOpts + @($target.Ssh, $check)
    if ($DryRun) { Show-RoverCommand $ssh $sshArgs }
    $answer = & $ssh @sshArgs
    if ($LASTEXITCODE -ne 0) { throw "cannot reach $($target.Ssh) with ssh (exit $LASTEXITCODE): is the Pi on, in Tailscale, and does key login work? (ssh $($target.Ssh))" }
    $info = @{}
    foreach ($line in $answer) { if ($line -match '^([A-Z]+)=(.*)$') { $info[$Matches[1]] = $Matches[2] } }
    if (-not $UserMode -and -not $AskSudo -and $info['SUDO'] -ne 'yes') {
        Write-Host "sudo on the Pi asks for a password: installing in USER MODE (the service of $($target.User), nothing as root)." -ForegroundColor Yellow
        $UserMode = $true
    }
    if ($UserMode) {
        $info['JRE'] = $info['JREU']; $info['CURRENT'] = $info['CURRENTU']
    } else {
        $info['JRE'] = $info['JRES']; $info['CURRENT'] = $info['CURRENTS']
    }
    Write-Host "Pi: $($info['ARCH']), java: $(if ($info['JAVA']) { $info['JAVA'] } else { 'none' }), installed build: $(if ($info['CURRENT']) { $info['CURRENT'] -replace '^releases/', '' } else { 'none' })"
    if ($info['ARCH'] -ne 'aarch64') { Write-Warning "the Pi says it is '$($info['ARCH'])', not aarch64: the bundled Java runtime would not run there" }
    if ($sendJre -and $info['JRE'] -eq $jreVersion) {
        Write-Host "The Pi already has the bundled Java runtime ${jreVersion} - not sent again."
        $sendJre = $false
    }

    # ---- 3. copy
    $files = @($program, $install)
    if ($sendJre) { $files += $jre }
    $mb = ($files | ForEach-Object { (Get-Item $_).Length } | Measure-Object -Sum).Sum / 1MB
    Write-RoverStep ("Copying {0} file(s), {1:N1} MB" -f $files.Count, $mb)
    # paths relative to build\rover with / (a "C:\..." could be read as a host "C" by an scp that is not Windows' own)
    $relative = $files | ForEach-Object { $_.Substring($out.Length + 1).Replace('\', '/') }
    $scpArgs = $scpOpts + $relative + @("$($target.Scp):draupne-rover-upload/")
    if ($DryRun) { Show-RoverCommand $scp $scpArgs }
    Push-Location $out
    try {
        & $scp @scpArgs
        $rc = $LASTEXITCODE
    } finally {
        Pop-Location
    }
    if ($rc -ne 0) { throw "scp failed (exit $rc)" }

    # ---- 4. install
    if ($UserMode) {
        Write-RoverStep "Installing on the Pi (install.sh --user-mode, no root)"
        $remote = "bash ~/draupne-rover-upload/install.sh --user-mode --bundle ~/draupne-rover-upload/$($props['program'])"
    } else {
        Write-RoverStep "Installing on the Pi (install.sh)"
        $remote = "$sudo bash ~/draupne-rover-upload/install.sh --user $($target.User) --bundle ~/draupne-rover-upload/$($props['program'])"
    }
    if ($sendJre) { $remote += " --jre ~/draupne-rover-upload/$($props['jre'])" }
    if ($DryRun) { $remote += ' --dry-run' }
    $sshArgs = $sshOpts + @($target.Ssh, $remote)
    if ($AskSudo -and -not $UserMode) { $sshArgs = @('-t') + $sshArgs } # a terminal for sudo's password prompt
    if ($DryRun) { Show-RoverCommand $ssh $sshArgs }
    & $ssh @sshArgs
    $rc = $LASTEXITCODE
    if ($rc -eq 3) { throw "installed, but the service is NOT running - see the log above (tools\rover\pi-logs.ps1 -Pi $Pi)" }
    if ($rc -ne 0) { throw "install.sh failed on the Pi (exit $rc); the upload stays in ~/draupne-rover-upload" }

    # ---- 5. tidy up
    $tidy = $sshOpts + @($target.Ssh, 'rm -rf ~/draupne-rover-upload')
    & $ssh @tidy
    Write-Host ""
    if ($DryRun) { Write-Host "DRY RUN done: nothing installed on $($target.Ssh)" -ForegroundColor Green }
    else { Write-Host "DEPLOYED build $($props['build']) to $($target.Ssh)$(if ($UserMode) { ' (user mode)' })" -ForegroundColor Green }
    exit 0
} catch {
    Write-Host ""
    Write-Host "DEPLOY FAILED: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
