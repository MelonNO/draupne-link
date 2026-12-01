# Stand-in for scp in deploy-test.ps1: copies into ROVER_FAKE_HOME instead of the Pi. Never connects.
$files = @()
for ($i = 0; $i -lt $args.Count - 1; $i++) {
    if ($args[$i] -in @('-o', '-i', '-P')) { $i++; continue }
    $files += $args[$i]
}
$dest = $args[$args.Count - 1]
if ($dest -notmatch '^[^@]+@[^:]+:(.+)$') { Write-Error "bad scp target $dest"; exit 1 }
$dir = Join-Path $env:ROVER_FAKE_HOME $Matches[1]
New-Item -ItemType Directory -Force $dir | Out-Null
foreach ($f in $files) { Copy-Item $f $dir }
exit 0
