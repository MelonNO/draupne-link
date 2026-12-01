# Shared by deploy.ps1, pi-logs.ps1 and pi-service.ps1 (dot-sourced): the Pi's address checked, ssh and scp found,
# their options. Windows PowerShell 5.1. Nothing here connects anywhere by itself.

function Get-RoverTarget([string]$Pi) {
    # user@address: a Linux login name, and a host name, an IPv4 address or an IPv6 address (bare or in [])
    if ($Pi -cnotmatch '^(?<user>[a-z_][a-z0-9_-]{0,31})@(?<host>[A-Za-z0-9][A-Za-z0-9._-]*|\[?[0-9A-Fa-f:.]+(%[A-Za-z0-9]+)?\]?)$') {
        throw "-Pi must be <user>@<address> (the Pi's login and its Tailscale name or address) - got '$Pi'"
    }
    $h = $Matches['host'].Trim('[', ']')
    $scpHost = if ($h.Contains(':')) { "[$h]" } else { $h }
    return [pscustomobject]@{ User = $Matches['user']; Host = $h; Ssh = "$($Matches['user'])@$h"; Scp = "$($Matches['user'])@$scpHost" }
}

function Find-RoverTool([string]$Name) {
    # tests only (tools/rover/test/deploy-test.ps1): DRAUPNE_ROVER_SSH / DRAUPNE_ROVER_SCP name a stand-in
    $standIn = [Environment]::GetEnvironmentVariable("DRAUPNE_ROVER_$($Name.ToUpper())")
    if ($standIn) { return $standIn }
    # Windows' own OpenSSH first, else whatever is on PATH (Git's)
    $own = Join-Path $env:SystemRoot "System32\OpenSSH\$Name.exe"
    if (Test-Path $own) { return $own }
    $cmd = Get-Command $Name -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw "$Name not found: install Windows' OpenSSH client (Settings > Apps > Optional features) or Git for Windows"
}

function Get-RoverSshOptions([string]$Key, [int]$Port, [switch]$ForScp) {
    # BatchMode: never a password prompt (key login only); a new host key is taken, a changed one refused
    $o = @('-o', 'BatchMode=yes', '-o', 'ConnectTimeout=15', '-o', 'ServerAliveInterval=15', '-o', 'ServerAliveCountMax=4',
        '-o', 'StrictHostKeyChecking=accept-new')
    if ($Key) {
        if (-not (Test-Path $Key)) { throw "no key file $Key" }
        $o += @('-i', $Key)
    }
    if ($Port -gt 0) { $o += @($(if ($ForScp) { '-P' } else { '-p' }), "$Port") }
    return $o
}

function Write-RoverStep([string]$Text) {
    Write-Host ""
    Write-Host "==> $Text" -ForegroundColor Cyan
}

function Show-RoverCommand([string]$Exe, [string[]]$Arguments) {
    $shown = ($Arguments | ForEach-Object { if ($_ -match '\s') { '"' + $_ + '"' } else { $_ } }) -join ' '
    Write-Host "    $([IO.Path]::GetFileName($Exe)) $shown" -ForegroundColor DarkGray
}
