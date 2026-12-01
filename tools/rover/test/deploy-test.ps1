# Tries deploy.ps1, pi-service.ps1 and pi-logs.ps1 on THIS PC without a Pi: ssh and scp are stand-ins (fake-ssh.ps1,
# fake-scp.ps1) that run the Pi's commands in Git Bash against a test root under build\rover\deploy-test.
# Never connects anywhere. Windows PowerShell 5.1:
#   powershell -ExecutionPolicy Bypass -File tools\rover\test\deploy-test.ps1 [-NoBuild]
param([switch]$NoBuild)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..')).Path
$work = Join-Path $repo 'build\rover\deploy-test'
if (Test-Path $work) { Remove-Item -Recurse -Force $work }
$piHome = Join-Path $work 'root\home\pilot' # the Pi's ~ (install.sh --user-mode --root puts the user's files there too)
New-Item -ItemType Directory -Force $piHome, (Join-Path $work 'tmp') | Out-Null

$gitBash = Join-Path (Split-Path (Split-Path (Get-Command git).Source)) 'bin\bash.exe'
if (-not (Test-Path $gitBash)) { throw "no Git Bash at $gitBash" }
function ConvertTo-Unix([string]$p) { (& $gitBash -c 'cygpath -u "$1"' _ $p).Trim() }

$env:ROVER_FAKE_HOME = $piHome
$env:ROVER_FAKE_NOSUDO = '0'
$env:ROVER_FAKE_HOME_UNIX = ConvertTo-Unix $env:ROVER_FAKE_HOME
$env:ROVER_FAKE_ROOT_UNIX = ConvertTo-Unix (Join-Path $work 'root')
$env:ROVER_FAKE_BASH = $gitBash
$env:DRAUPNE_ROVER_SSH = Join-Path $PSScriptRoot 'fake-ssh.ps1'
$env:DRAUPNE_ROVER_SCP = Join-Path $PSScriptRoot 'fake-scp.ps1'
$env:MSYS = 'winsymlinks:sys'
$env:TMPDIR = ConvertTo-Unix (Join-Path $work 'tmp')

$script:pass = 0; $script:fail = 0
function Test-That([string]$What, [bool]$Ok) {
    if ($Ok) { $script:pass++; Write-Host "PASS $What" } else { $script:fail++; Write-Host "FAIL $What" -ForegroundColor Red }
}
function Invoke-Tool([string]$Script, [string[]]$Arguments) {
    $ErrorActionPreference = 'Continue' # the child's stderr is not an error here
    $log = Join-Path $work ("{0}-{1}.txt" -f [IO.Path]::GetFileNameWithoutExtension($Script), (Get-Random))
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $repo "tools\rover\$Script") @Arguments *> $log
    $rc = $LASTEXITCODE
    return [pscustomobject]@{ Code = $rc; Text = (Get-Content $log -Raw) }
}
$opt = Join-Path $work 'root\opt\draupne-rover'

Write-Host "== deploy: a bad -Pi is refused before anything runs"
$r = Invoke-Tool 'deploy.ps1' @('-Pi', 'pilot@bad host', '-NoBuild')
Test-That 'bad -Pi: exit 1' ($r.Code -eq 1)
Test-That 'bad -Pi: says why' ($r.Text -match '-Pi must be')
Test-That 'bad -Pi: nothing sent' (-not (Test-Path (Join-Path $piHome 'ssh-calls.txt')))

Write-Host "== deploy -DryRun installs nothing"
$r = Invoke-Tool 'deploy.ps1' @('-Pi', 'pilot@rover-test', '-NoBuild', '-DryRun')
Test-That 'dry run: exit 0' ($r.Code -eq 0)
Test-That 'dry run: says so' ($r.Text -match 'DRY RUN done')
Test-That 'dry run: install.sh got --dry-run' ((Get-Content (Join-Path $piHome 'ssh-calls.txt') | Where-Object { $_ -match 'install\.sh .* --dry-run$' }).Count -eq 1)
Test-That 'dry run: nothing under /opt' (-not (Test-Path (Join-Path $work 'root\opt\draupne-rover\releases')))
Test-That 'dry run: upload folder removed' (-not (Test-Path (Join-Path $piHome 'draupne-rover-upload')))

Write-Host "== deploy: build, check, copy, install, tidy up"
$a = @('-Pi', 'pilot@rover-test')
if ($NoBuild) { $a += '-NoBuild' }
$r = Invoke-Tool 'deploy.ps1' $a
Test-That 'deploy: exit 0' ($r.Code -eq 0)
Test-That 'deploy: says DEPLOYED' ($r.Text -match 'DEPLOYED build')
Test-That 'deploy: current release installed' (@(Get-ChildItem (Join-Path $opt 'releases\*\bin\rover-pi')).Count -eq 1)
Test-That 'deploy: unit for the user from -Pi' ((Get-Content (Join-Path $work 'root\etc\systemd\system\draupne-rover.service')) -contains 'User=pilot')
Test-That 'deploy: upload folder removed after success' (-not (Test-Path (Join-Path $piHome 'draupne-rover-upload')))
Test-That 'deploy: no JRE sent by default' (-not (Test-Path (Join-Path $opt 'jre')))
$calls = Get-Content (Join-Path $piHome 'ssh-calls.txt')
Test-That 'deploy: sudo -n for install.sh' (($calls | Where-Object { $_ -like 'sudo -n bash ~/draupne-rover-upload/install.sh --user pilot --bundle ~/draupne-rover-upload/draupne-rover-*.tar.gz' }).Count -eq 1)
Test-That 'deploy: the check reached bash intact (ARCH= line)' ($r.Text -match 'Pi: x86_64')

Write-Host "== deploy -WithJre sends the runtime once"
$r = Invoke-Tool 'deploy.ps1' @('-Pi', 'pilot@rover-test', '-WithJre', '-NoBuild')
# (-NoBuild: the JRE archive must already be in build\rover - gradlew roverJre)
Test-That 'deploy -WithJre: exit 0' ($r.Code -eq 0)
Test-That 'deploy -WithJre: runtime unpacked' (Test-Path (Join-Path $opt 'jre\.draupne-jre'))
Test-That 'deploy -WithJre: --jre passed' ((Get-Content (Join-Path $piHome 'ssh-calls.txt') | Where-Object { $_ -match ' --jre ~/draupne-rover-upload/draupne-rover-jre-' }).Count -eq 1)

Write-Host "== a failing install.sh makes deploy fail and keeps the upload"
$r = Invoke-Tool 'deploy.ps1' @('-Pi', 'root@rover-test', '-NoBuild')
Test-That 'install refused (root): deploy exit 1' ($r.Code -eq 1)
Test-That 'install refused: says DEPLOY FAILED' ($r.Text -match 'DEPLOY FAILED')
Test-That 'install refused: upload kept' (Test-Path (Join-Path $piHome 'draupne-rover-upload'))

Write-Host "== pi-linkkey: the key from the PC's settings, on stdin, replacing only the key line"
$props = Join-Path $work 'root\var\lib\draupne-rover\rover.properties'
Test-That 'install made rover.properties without a key' ((Test-Path $props) -and -not ((Get-Content $props) -match '^key='))
$pcSettings = Join-Path $work 'pc-settings.properties'
Set-Content -Path $pcSettings -Value @('rcRate=50', 'key=TESTKEY-one_1', 'port=6286') -Encoding ASCII
$r = Invoke-Tool 'pi-linkkey.ps1' @('-Pi', 'pilot@rover-test', '-Settings', $pcSettings)
Test-That 'pi-linkkey: exit 0' ($r.Code -eq 0)
$lines = Get-Content $props
Test-That 'pi-linkkey: key written' (($lines | Where-Object { $_ -ceq 'key=TESTKEY-one_1' }).Count -eq 1)
Test-That 'pi-linkkey: comments kept' (($lines | Where-Object { $_ -like '# key*' }).Count -eq 1)
Test-That 'pi-linkkey: no CR in the file' (-not ([IO.File]::ReadAllText($props).Contains("`r")))
Test-That 'pi-linkkey: key never on a command line' (-not ((Get-Content (Join-Path $piHome 'ssh-calls.txt') -Raw).Contains('TESTKEY')))
Test-That 'pi-linkkey: key never printed' (-not $r.Text.Contains('TESTKEY'))
Set-Content -Path $pcSettings -Value @('key = TESTKEY-two_2') -Encoding ASCII
$r = Invoke-Tool 'pi-linkkey.ps1' @('-Pi', 'pilot@rover-test', '-Settings', $pcSettings)
$lines = Get-Content $props
Test-That 'pi-linkkey again: the one key line replaced' ((@($lines | Where-Object { $_ -match '^key' }).Count -eq 1) -and ($lines -contains 'key=TESTKEY-two_2'))
Set-Content -Path $pcSettings -Value @('rcRate=50') -Encoding ASCII
$r = Invoke-Tool 'pi-linkkey.ps1' @('-Pi', 'pilot@rover-test', '-Settings', $pcSettings)
Test-That 'pi-linkkey: no key on the PC refused' ($r.Code -eq 1 -and $r.Text -match 'no key=')

Write-Host "== pi-service / pi-logs reach the Pi's shell intact (no systemd here: they must report failure)"
$r = Invoke-Tool 'pi-service.ps1' @('-Pi', 'pilot@rover-test', '-Action', 'status')
Test-That 'pi-service status: NOT RUNNING, exit 3' ($r.Code -eq 3 -and $r.Text -match 'NOT RUNNING')
Test-That 'pi-service status: shows current release' ($r.Text -match 'current: releases/')
$r = Invoke-Tool 'pi-service.ps1' @('-Pi', 'pilot@rover-test', '-Action', 'rollback')
# (one build deployed so far: nothing to go back to - install.sh must say so and the tool fail)
Test-That 'pi-service rollback without a previous release: exit 1' ($r.Code -eq 1)
Test-That 'pi-service rollback: says why' ($r.Text -match 'no previous release')
$r = Invoke-Tool 'pi-service.ps1' @('-Pi', 'pilot@rover-test', '-Action', 'bogus')
Test-That 'pi-service: unknown action refused' ($r.Code -ne 0)
$r = Invoke-Tool 'pi-logs.ps1' @('-Pi', 'pilot@rover-test', '-Lines', '50')
$last = (Get-Content (Join-Path $piHome 'ssh-calls.txt'))[-1]
Test-That 'pi-logs: journalctl command' ($last -match 'rlog -n 50 --no-pager' -and $last -match 'journalctl -u draupne-rover')
Test-That 'pi-service status: system mode found' ((Invoke-Tool 'pi-service.ps1' @('-Pi', 'pilot@rover-test', '-Action', 'status')).Text -match 'mode: system')

Write-Host "== USER MODE: sudo asks for a password - deploy installs the user's own service by itself"
$env:ROVER_FAKE_NOSUDO = '1'
$uopt = Join-Path $piHome 'draupne-rover'
$r = Invoke-Tool 'deploy.ps1' @('-Pi', 'pilot@rover-test', '-NoBuild')
Test-That 'user: deploy exit 0' ($r.Code -eq 0)
Test-That 'user: one line says USER MODE' ($r.Text -match 'sudo on the Pi asks for a password: installing in USER MODE')
$last = (Get-Content (Join-Path $piHome 'ssh-calls.txt') | Where-Object { $_ -match 'install\.sh' })[-1]
Test-That 'user: install.sh --user-mode, without sudo' ($last -like 'bash ~/draupne-rover-upload/install.sh --user-mode --bundle *' -and $last -notmatch 'sudo')
Test-That 'user: release in ~/draupne-rover' (@(Get-ChildItem (Join-Path $uopt 'releases\*\bin\rover-pi')).Count -eq 1)
Test-That 'user: unit in ~/.config/systemd/user' (Test-Path (Join-Path $piHome '.config\systemd\user\draupne-rover.service'))
Test-That 'user: conf in ~/.config' (Test-Path (Join-Path $piHome '.config\draupne-rover.conf'))
Test-That 'user: says DEPLOYED' ($r.Text -match 'DEPLOYED build')
$uprops = Join-Path $uopt 'state\rover.properties'
Set-Content -Path $pcSettings -Value @('key=TESTKEY-user_3') -Encoding ASCII
$r = Invoke-Tool 'pi-linkkey.ps1' @('-Pi', 'pilot@rover-test', '-Settings', $pcSettings)
Test-That 'user: pi-linkkey exit 0' ($r.Code -eq 0)
Test-That 'user: key in ~/draupne-rover/state/rover.properties' ((Get-Content $uprops) -contains 'key=TESTKEY-user_3')
Test-That 'user: system state left alone' (-not ((Get-Content $props) -contains 'key=TESTKEY-user_3'))
$r = Invoke-Tool 'pi-service.ps1' @('-Pi', 'pilot@rover-test', '-Action', 'status')
Test-That 'user: pi-service finds the user mode' ($r.Text -match 'mode: user' -and $r.Code -eq 3)
$a = @('-Pi', 'pilot@rover-test')
$r = Invoke-Tool 'deploy.ps1' $a
Test-That 'user: second deploy exit 0' ($r.Code -eq 0)
$r = Invoke-Tool 'pi-service.ps1' @('-Pi', 'pilot@rover-test', '-Action', 'rollback')
Test-That 'user: rollback with install.sh --user-mode' (((Get-Content (Join-Path $piHome 'ssh-calls.txt'))[-1]) -match 'install\.sh --user-mode --rollback')
Test-That 'user: rolled back (or said why)' ($r.Text -match 'Rolling back' -or ($NoBuild -and $r.Text -match 'no previous release'))
$r = Invoke-Tool 'pi-logs.ps1' @('-Pi', 'pilot@rover-test', '-Lines', '30')
Test-That 'user: pi-logs asks the user journal' (((Get-Content (Join-Path $piHome 'ssh-calls.txt'))[-1]) -match 'journalctl --user -u draupne-rover')
$env:ROVER_FAKE_NOSUDO = '0'
$r = Invoke-Tool 'deploy.ps1' @('-Pi', 'pilot@rover-test', '-NoBuild', '-UserMode')
Test-That 'user: -UserMode even where sudo works' ($r.Code -eq 0 -and ((Get-Content (Join-Path $piHome 'ssh-calls.txt') | Where-Object { $_ -match 'install\.sh' })[-1]) -match '--user-mode')

Write-Host ""
Write-Host "$($script:pass) passed, $($script:fail) failed (outputs in $work)"
if ($script:fail -gt 0) { exit 1 }
exit 0
