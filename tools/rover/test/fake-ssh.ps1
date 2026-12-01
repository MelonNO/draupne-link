# Stand-in for ssh in deploy-test.ps1: runs the command meant for the Pi in Git Bash on this PC instead, with ~ as
# ROVER_FAKE_HOME, sudo left out and install.sh pointed at the test root (--root ROVER_FAKE_ROOT). Never connects.
$remote = $args[$args.Count - 1]
Add-Content -Path (Join-Path $env:ROVER_FAKE_HOME 'ssh-calls.txt') -Value $remote
$cmd = $remote -replace 'sudo -n true', 'true' -replace 'sudo -n ', ''
$cmd = $cmd.Replace('~/', "$($env:ROVER_FAKE_HOME_UNIX)/").Replace('/opt/draupne-rover', "$($env:ROVER_FAKE_ROOT_UNIX)/opt/draupne-rover")
if ($cmd -match 'install\.sh') { $cmd += " --root $($env:ROVER_FAKE_ROOT_UNIX)" }
& $env:ROVER_FAKE_BASH -c $cmd
exit $LASTEXITCODE
