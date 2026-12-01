# Stand-in for ssh in deploy-test.ps1: runs the command meant for the Pi in Git Bash on this PC instead, with ~ as
# ROVER_FAKE_HOME (the test root's home/<user>), /opt, /var/lib and /etc/systemd/system's rover files under
# ROVER_FAKE_ROOT, sudo left out (ROVER_FAKE_NOSUDO=1: sudo asks for a password, so 'sudo -n true' fails), and every
# install.sh pointed at the test root (--root, --user). Standard input is passed on. Never connects.
$remote = $args[$args.Count - 1]
$user = ($args[$args.Count - 2] -split '@')[0]
Add-Content -Path (Join-Path $env:ROVER_FAKE_HOME 'ssh-calls.txt') -Value $remote
$sudoCheck = if ($env:ROVER_FAKE_NOSUDO -eq '1') { 'false' } else { 'true' }
$cmd = $remote -replace 'sudo -n true', $sudoCheck -replace 'sudo -n ', ''
$cmd = $cmd.Replace('~/', "$($env:ROVER_FAKE_HOME_UNIX)/")
$cmd = $cmd.Replace('/opt/draupne-rover', "$($env:ROVER_FAKE_ROOT_UNIX)/opt/draupne-rover")
$cmd = $cmd.Replace('/var/lib/draupne-rover', "$($env:ROVER_FAKE_ROOT_UNIX)/var/lib/draupne-rover")
$cmd = $cmd.Replace('/etc/systemd/system/', "$($env:ROVER_FAKE_ROOT_UNIX)/etc/systemd/system/")
$cmd = $cmd.Replace('install.sh', "install.sh --root $($env:ROVER_FAKE_ROOT_UNIX) --user $user")
if ($MyInvocation.ExpectingInput) { $input | & $env:ROVER_FAKE_BASH -c $cmd } else { & $env:ROVER_FAKE_BASH -c $cmd }
exit $LASTEXITCODE
