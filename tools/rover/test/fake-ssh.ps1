# Stand-in for ssh in deploy-test.ps1: runs the command meant for the Pi in Git Bash on this PC instead, with ~ as
# ROVER_FAKE_HOME, /opt and /var/lib's rover folders under ROVER_FAKE_ROOT, sudo left out, and install.sh pointed at
# the test root (--root). Standard input is passed on. Never connects.
$remote = $args[$args.Count - 1]
Add-Content -Path (Join-Path $env:ROVER_FAKE_HOME 'ssh-calls.txt') -Value $remote
$cmd = $remote -replace 'sudo -n true', 'true' -replace 'sudo -n ', ''
$cmd = $cmd.Replace('~/', "$($env:ROVER_FAKE_HOME_UNIX)/")
$cmd = $cmd.Replace('/opt/draupne-rover', "$($env:ROVER_FAKE_ROOT_UNIX)/opt/draupne-rover")
$cmd = $cmd.Replace('/var/lib/draupne-rover', "$($env:ROVER_FAKE_ROOT_UNIX)/var/lib/draupne-rover")
if ($cmd -match 'install\.sh') { $cmd += " --root $($env:ROVER_FAKE_ROOT_UNIX)" }
if ($MyInvocation.ExpectingInput) { $input | & $env:ROVER_FAKE_BASH -c $cmd } else { & $env:ROVER_FAKE_BASH -c $cmd }
exit $LASTEXITCODE
