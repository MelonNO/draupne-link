#!/usr/bin/env bash
# Tries install.sh, uninstall.sh and the launcher on THIS machine under a test root (build/rover/test-root): no system
# change, no Pi. Git Bash on Windows or Linux. Run after `gradlew roverBundle roverJre`:
#   bash tools/rover/test/install-test.sh [--with-jre]
set -euo pipefail

repo="$(cd "$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")/../../.." && pwd)"
out="$repo/build/rover"
work="$out/test"
root="$work/root"
export TMPDIR="$work/tmp"
export MSYS=winsymlinks:sys # Git Bash: symlinks it can read back (Windows needs no rights for these)
with_jre=0
[[ "${1:-}" == --with-jre ]] && with_jre=1

pass=0
fail=0
ok() { pass=$((pass + 1)); printf 'PASS %s\n' "$*"; }
bad() { fail=$((fail + 1)); printf 'FAIL %s\n' "$*"; }
check() { # description command...
    local d="$1"; shift
    if "$@"; then ok "$d"; else bad "$d"; fi
}
link() { readlink "$1" 2>/dev/null || true; }

bundle="$out/draupne-rover-$(sed -n 's/^program=draupne-rover-//p' "$out/bundle.properties" | sed 's/\.tar\.gz$//').tar.gz"
[[ -f "$bundle" ]] || { echo "no bundle: run gradlew roverBundle first"; exit 2; }
rm -rf "$work"
mkdir -p "$TMPDIR" "$root" "$work/bundles"

# three builds of the program: the real one and two with another BUILD (as the next deploys would be)
mk_build() { # name -> archive path
    local d="$work/bundles/$1"
    mkdir -p "$d"
    tar -xzf "$bundle" -C "$d"
    local top
    top="$(ls "$d")"
    sed -i "s/^BUILD=.*/BUILD=$1/" "$d/$top/VERSION"
    tar -czf "$work/bundles/draupne-rover-$1.tar.gz" -C "$d" "$top"
    printf '%s' "$work/bundles/draupne-rover-$1.tar.gz"
}
b1="$bundle"
build1="$(tar -xzOf "$bundle" --wildcards '*/VERSION' | sed -n 's/^BUILD=//p')"
b2="$(mk_build 9.9.1-test2)"
b3="$(mk_build 9.9.1-test3)"
inst() { bash "$repo/tools/rover/pi/install.sh" --root "$root" "$@"; }
opt="$root/opt/draupne-rover"

echo "== dry run on an empty root changes nothing"
dry_root="$work/dry-root"
mkdir -p "$dry_root"
bash "$repo/tools/rover/pi/install.sh" --root "$dry_root" --dry-run --user pilot --bundle "$b1" > "$work/dry.txt"
check "dry run: no files" test -z "$(find "$dry_root" -mindepth 1 | head -n 1)"
check "dry run: says it would write the unit" grep -q 'would write .*draupne-rover.service' "$work/dry.txt"

echo "== first install"
TEST_HAVE_FFMPEG=0 TEST_IN_DIALOUT=0 TEST_HAVE_MM=1 inst --user pilot --bundle "$b1" > "$work/i1.txt"
check "current -> first build" test "$(link "$opt/current")" = "releases/$build1"
check "no previous yet" test ! -e "$opt/previous"
check "launcher executable" test -x "$opt/current/bin/rover-pi"
check "jars there" test -n "$(ls "$opt/current/lib/"*.jar)"
check "release marked complete" test -f "$opt/current/.complete"
check "conf made with defaults" grep -q '^FC=serial:/dev/serial/by-id/usb-ArduPilot_\*-if00$' "$root/etc/draupne-rover.conf"
check "unit: User=pilot" grep -qx 'User=pilot' "$root/etc/systemd/system/draupne-rover.service"
check "unit: no placeholder left" bash -c "! grep -q @ '$root/etc/systemd/system/draupne-rover.service'"
check "unit: restart always" grep -qx 'Restart=always' "$root/etc/systemd/system/draupne-rover.service"
check "udev rule written (ModemManager present)" test -f "$root/etc/udev/rules.d/70-draupne-rover-modemmanager.rules"
check "state dir" test -d "$root/var/lib/draupne-rover"
check "rover.properties made, no key in it" bash -c "test -f '$root/var/lib/draupne-rover/rover.properties' && ! grep -q '^key=' '$root/var/lib/draupne-rover/rover.properties'"
check "manifest: ffmpeg" grep -qx 'package ffmpeg' "$opt/install.manifest"
check "manifest: dialout" grep -qx 'group dialout pilot' "$opt/install.manifest"
check "manifest: conf" grep -qx 'file conf' "$opt/install.manifest"
check "would usermod" grep -q 'would: usermod -aG dialout pilot' "$work/i1.txt"
check "would restart" grep -q 'would: systemctl restart draupne-rover' "$work/i1.txt"
check "no CR in installed scripts" bash -c "! grep -l \$'\\r' '$opt/current/bin/rover-pi' '$opt/current/'*.sh '$root/etc/systemd/system/draupne-rover.service'"

echo "== the same again: nothing to do, the pilot's conf kept"
echo 'NAME=edited' >> "$root/etc/draupne-rover.conf"
inst --user pilot --bundle "$b1" > "$work/i1b.txt"
check "conf kept" grep -qx 'NAME=edited' "$root/etc/draupne-rover.conf"
check "says unchanged" grep -q 'unchanged' "$work/i1b.txt"
check "manifest without duplicates" test "$(sort "$opt/install.manifest" | uniq -d | wc -l)" -eq 0

echo "== second and third build: previous kept, older removed"
inst --user pilot --bundle "$b2" > "$work/i2.txt"
check "current -> test2" test "$(link "$opt/current")" = "releases/9.9.1-test2"
check "previous -> first" test "$(link "$opt/previous")" = "releases/$build1"
inst --user pilot --bundle "$b3" > "$work/i3.txt"
check "current -> test3" test "$(link "$opt/current")" = "releases/9.9.1-test3"
check "previous -> test2" test "$(link "$opt/previous")" = "releases/9.9.1-test2"
check "first build removed" test ! -e "$opt/releases/$build1"
check "two releases kept" test "$(ls "$opt/releases" | wc -l)" -eq 2

echo "== rollback"
inst --rollback > "$work/rb.txt"
check "rollback: current -> test2" test "$(link "$opt/current")" = "releases/9.9.1-test2"
check "rollback: previous -> test3" test "$(link "$opt/previous")" = "releases/9.9.1-test3"
check "rollback: would restart" grep -q 'would: systemctl restart draupne-rover' "$work/rb.txt"
inst --rollback > /dev/null
check "rollback twice: back on test3" test "$(link "$opt/current")" = "releases/9.9.1-test3"

echo "== no Java 21 on the system: apt"
TEST_HAVE_JAVA=0 inst --user pilot --bundle "$b3" > "$work/j0.txt"
check "would apt install openjdk-21" grep -q 'would: apt-get install -y --no-install-recommends openjdk-21-jre-headless' "$work/j0.txt"

echo "== refused"
if inst --user root --bundle "$b3" > /dev/null 2>&1; then bad "root as service user refused"; else ok "root as service user refused"; fi
if inst --user 'a;b' --bundle "$b3" > /dev/null 2>&1; then bad "odd user name refused"; else ok "odd user name refused"; fi
echo junk > "$work/bundles/draupne-rover-junk.tar.gz"
if inst --user pilot --bundle "$work/bundles/draupne-rover-junk.tar.gz" > /dev/null 2>&1; then bad "damaged archive refused"; else ok "damaged archive refused"; fi
check "still on test3 after refusals" test "$(link "$opt/current")" = "releases/9.9.1-test3"

if ((with_jre)); then
    echo "== bundled JRE"
    jre="$out/$(sed -n 's/^jre=//p' "$out/bundle.properties")"
    cp "$jre" "$work/bundles/bad-jre.tar.gz" && printf 'x' >> "$work/bundles/bad-jre.tar.gz"
    if inst --user pilot --bundle "$b3" --jre "$work/bundles/bad-jre.tar.gz" > "$work/jbad.txt" 2>&1; then bad "JRE with a wrong SHA-256 refused"; else ok "JRE with a wrong SHA-256 refused"; fi
    inst --user pilot --bundle "$b3" --jre "$jre" > "$work/j1.txt"
    check "jre unpacked" test -f "$opt/jre/bin/java"
    check "jre marker" grep -q '^VERSION=21' "$opt/jre/.draupne-jre"
    inst --user pilot --bundle "$b3" --jre "$jre" > "$work/j2.txt"
    check "jre not unpacked twice" grep -q 'Bundled Java runtime .* is installed' "$work/j2.txt"
fi

echo "== launcher"
conf="$work/launcher.conf"
dev="$work/dev/serial/by-id"
mkdir -p "$dev"
: > "$dev/usb-ArduPilot_TESTBOARD_0-if00"
: > "$dev/usb-ArduPilot_TESTBOARD_0-if02"
printf 'FC=serial:%s/usb-ArduPilot_*-if00\nCAMERA_URL="rtsp://camera/x"\nNAME=rover one\n# comment\nARGS=--x 1\n' "$dev" > "$conf"
cmdline="$(DRAUPNE_ROVER_CONF="$conf" DRAUPNE_ROVER_DRY=1 "$opt/current/bin/rover-pi" --state "$work/state" 2>&1)"
check "launcher: pattern -> if00" grep -q -- "--fc serial:$dev/usb-ArduPilot_TESTBOARD_0-if00 " <<< "$cmdline"
check "launcher: camera unquoted" grep -q -- '--camera rtsp://camera/x' <<< "$cmdline"
check "launcher: name with a space" grep -q -- '--name rover\\ one' <<< "$cmdline"
check "launcher: ARGS split" grep -q -- '--x 1 --state' <<< "$cmdline"
check "launcher: headless" grep -q -- '-Djava.awt.headless=true' <<< "$cmdline"
check "launcher: tmpdir in state" grep -q -- "-Djava.io.tmpdir=$work/state/tmp" <<< "$cmdline"
printf 'FC=serial:%s/usb-ArduPilot_*-if00:115200\n' "$dev" > "$conf"
cmdline="$(DRAUPNE_ROVER_CONF="$conf" DRAUPNE_ROVER_DRY=1 "$opt/current/bin/rover-pi" 2>&1)"
check "launcher: pattern with a baud rate" grep -q -- "--fc serial:$dev/usb-ArduPilot_TESTBOARD_0-if00:115200 " <<< "$cmdline"
printf 'FC=serial:%s/usb-Nothing_*-if00\n' "$dev" > "$conf"
cmdline="$(DRAUPNE_ROVER_CONF="$conf" DRAUPNE_ROVER_DRY=1 "$opt/current/bin/rover-pi" 2>&1)"
check "launcher: no match -> /dev/ttyACM0" grep -q -- '--fc serial:/dev/ttyACM0' <<< "$cmdline"
printf 'FC=\n' > "$conf"
cmdline="$(DRAUPNE_ROVER_CONF="$conf" DRAUPNE_ROVER_DRY=1 "$opt/current/bin/rover-pi" 2>&1)"
check "launcher: FC empty -> no --fc" bash -c "! grep -q -- '--fc' <<< '$cmdline'"
cmdline="$(DRAUPNE_ROVER_CONF="$work/none.conf" DRAUPNE_ROVER_DRY=1 "$opt/current/bin/rover-pi" 2>&1)"
check "launcher: no conf -> default pattern, fallback" grep -q -- '--fc serial:/dev/ttyACM0' <<< "$cmdline"

echo "== the launcher really starting the program (this machine's java; without a key the real one stops at once)"
printf 'FC=serial:/dev/ttyACM0\nWAIT_TAILSCALE=0\n' > "$conf"
set +e
DRAUPNE_ROVER_CONF="$conf" timeout 12 "$opt/current/bin/rover-pi" --state "$work/state" > "$work/run.txt" 2>&1
set -e
# (no key and no Tailscale bind here on purpose: the real program must not take this PC's link port)
check "the program's main class ran from the installed release" grep -q 'RoverPi PLACEHOLDER started\|RoverPi: --key is required' "$work/run.txt"
check "no class or jar missing" bash -c "! grep -q 'ClassNotFound\|NoClassDefFound\|Could not find or load main class' '$work/run.txt'"

echo "== uninstall"
bash "$repo/tools/rover/pi/uninstall.sh" --root "$root" > "$work/un.txt"
check "opt removed" test ! -e "$opt"
check "unit removed" test ! -e "$root/etc/systemd/system/draupne-rover.service"
check "conf removed (made by install)" test ! -e "$root/etc/draupne-rover.conf"
check "udev rule removed" test ! -e "$root/etc/udev/rules.d/70-draupne-rover-modemmanager.rules"
check "state removed" test ! -e "$root/var/lib/draupne-rover"
check "would take pilot out of dialout" grep -q 'would: gpasswd -d pilot dialout' "$work/un.txt"
check "would remove ffmpeg" grep -q 'would: env DEBIAN_FRONTEND=noninteractive apt-get -y -q remove ffmpeg' "$work/un.txt"
check "would remove openjdk" grep -q 'remove openjdk-21-jre-headless' "$work/un.txt"

echo "== a conf that was there before is never removed"
mkdir -p "$root/etc"
echo 'FC=serial:/dev/ttyAMA0' > "$root/etc/draupne-rover.conf"
inst --user pilot --bundle "$b1" > /dev/null
check "pre-existing conf untouched by install" grep -qx 'FC=serial:/dev/ttyAMA0' "$root/etc/draupne-rover.conf"
bash "$repo/tools/rover/pi/uninstall.sh" --root "$root" > "$work/un2.txt"
check "pre-existing conf kept by uninstall" grep -qx 'FC=serial:/dev/ttyAMA0' "$root/etc/draupne-rover.conf"
check "ffmpeg not removed (was there)" bash -c "! grep -q 'remove ffmpeg' '$work/un2.txt'"

echo "== USER MODE: no root, the login user's own service"
uroot="$work/root-user"
mkdir -p "$uroot"
uhome="$uroot/home/pilot"
uopt="$uhome/draupne-rover"
inst_u() { bash "$repo/tools/rover/pi/install.sh" --root "$uroot" --user-mode --user pilot "$@"; }
TEST_LINGER=0 TEST_IN_DIALOUT=1 TEST_HAVE_MM=0 inst_u --bundle "$b1" > "$work/u1.txt"
check "user: current -> first build" test "$(link "$uopt/current")" = "releases/$build1"
check "user: state folder in the home" test -d "$uopt/state"
check "user: rover.properties in the state" test -f "$uopt/state/rover.properties"
check "user: conf in ~/.config" grep -q '^PORT=$' "$uhome/.config/draupne-rover.conf"
uunit="$uhome/.config/systemd/user/draupne-rover.service"
check "user: unit in ~/.config/systemd/user" test -f "$uunit"
check "user: unit WantedBy=default.target" grep -qx 'WantedBy=default.target' "$uunit"
check "user: unit without User= / SupplementaryGroups=" bash -c "! grep -q '^User=\|^SupplementaryGroups=' '$uunit'"
check "user: unit restart always, every 2 s, never gives up" bash -c "grep -qx 'Restart=always' '$uunit' && grep -qx 'RestartSec=2' '$uunit' && grep -qx 'StartLimitIntervalSec=0' '$uunit'"
check "user: unit starts the launcher in the home" grep -qx 'ExecStart=%h/draupne-rover/current/bin/rover-pi --state %h/draupne-rover/state' "$uunit"
check "user: nothing under /opt, /etc, /var" test -z "$(ls "$uroot" | grep -v '^home$')"
check "user: systemctl --user daemon-reload + enable" bash -c "grep -q 'would: systemctl --user daemon-reload' '$work/u1.txt' && grep -q 'would: systemctl --user enable draupne-rover' '$work/u1.txt'"
check "user: linger turned on" grep -q 'would: loginctl enable-linger pilot' "$work/u1.txt"
check "user: manifest has linger, no package, no group" bash -c "grep -qx 'linger pilot' '$uopt/install.manifest' && ! grep -q '^package\|^group' '$uopt/install.manifest'"
check "user: restarted with systemctl --user" grep -q 'would: systemctl --user restart draupne-rover' "$work/u1.txt"
check "user: no sudo, apt, usermod, udevadm anywhere" bash -c "! grep -q 'sudo \|apt-get\|usermod\|udevadm\|would: systemctl [^-]' '$work/u1.txt'"
TEST_LINGER=1 inst_u --bundle "$b2" > "$work/u2.txt"
check "user: second build current, first previous" bash -c "test \"\$(readlink '$uopt/current')\" = releases/9.9.1-test2 && test \"\$(readlink '$uopt/previous')\" = 'releases/$build1'"
check "user: linger already on - left alone" bash -c "! grep -q 'enable-linger' '$work/u2.txt'"
inst_u --rollback > "$work/u-rb.txt"
check "user: rollback" test "$(link "$uopt/current")" = "releases/$build1"
check "user: rollback restarts with systemctl --user" grep -q 'would: systemctl --user restart draupne-rover' "$work/u-rb.txt"
if TEST_HAVE_JAVA=0 TEST_HAVE_FFMPEG=0 inst_u --bundle "$b3" > "$work/u-nojava.txt" 2>&1; then bad "user: no Java/ffmpeg stops"; else ok "user: no Java/ffmpeg stops"; fi
check "user: says the exact apt line" grep -q 'sudo apt-get install -y openjdk-21-jre-headless ffmpeg' "$work/u-nojava.txt"
check "user: still on the first build after the stop" test "$(link "$uopt/current")" = "releases/$build1"
TEST_IN_DIALOUT=0 TEST_HAVE_MM=1 inst_u --bundle "$b3" > "$work/u-warn.txt" 2>&1
check "user: not in dialout -> the usermod line" grep -q 'sudo usermod -aG dialout pilot' "$work/u-warn.txt"
check "user: ModemManager -> the udev line, no rule written" bash -c "grep -q 'sudo cp .*70-draupne-rover-modemmanager.rules /etc/udev/rules.d/' '$work/u-warn.txt' && test ! -e '$uroot/etc'"
if bash "$repo/tools/rover/pi/install.sh" --user-mode --root "$uroot" --bundle "$b3" > /dev/null 2>&1; then bad "user: no user name refused (test root)"; else ok "user: no user name refused (test root)"; fi
# the launcher from the user layout: the conf from ~/.config, PORT passed on
printf 'FC=serial:/dev/ttyACM0\nPORT=7001\nCAMERA_URL=\n' > "$uhome/.config/draupne-rover.conf"
cmdline="$(HOME="$uhome" DRAUPNE_ROVER_DRY=1 "$uopt/current/bin/rover-pi" --state "$uopt/state" 2>&1)"
check "user launcher: conf from ~/.config, --port" grep -q -- '--fc serial:/dev/ttyACM0 --port 7001 --state' <<< "$cmdline"
check "user launcher: no --camera when CAMERA_URL is empty" bash -c "! grep -q -- '--camera' <<< '$cmdline'"
bash "$repo/tools/rover/pi/uninstall.sh" --root "$uroot" --user-mode --user pilot --keep-state > "$work/u-un1.txt"
check "user uninstall --keep-state: state kept" test -f "$uopt/state/rover.properties"
check "user uninstall --keep-state: releases gone" test ! -e "$uopt/releases"
check "user uninstall: unit gone" test ! -e "$uunit"
check "user uninstall: systemctl --user disable" grep -q 'would: systemctl --user disable --now draupne-rover' "$work/u-un1.txt"
check "user uninstall: linger back off" grep -q 'would: loginctl disable-linger pilot' "$work/u-un1.txt"
check "user uninstall: no sudo, apt" bash -c "! grep -q 'sudo \|apt-get' '$work/u-un1.txt'"

echo
echo "$pass passed, $fail failed (outputs in $work)"
((fail == 0))
