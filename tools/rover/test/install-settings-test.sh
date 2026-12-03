#!/usr/bin/env bash
# Rover round 8: install.sh's settings arguments and its two phases as the app's Pi install uses them - --no-start
# (everything installed, nothing started, the service not enabled), the link key written, then --start (refused without
# a key). Under a test root, with a small made-up program archive (no Gradle build needed): no system change, no Pi.
# Git Bash on Windows or Linux:
#   bash tools/rover/test/install-settings-test.sh
set -uo pipefail

repo="$(cd "$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")/../../.." && pwd)"
work="${INSTALL_SETTINGS_WORK:-$repo/build/rover/test-settings}"
export TMPDIR="$work/tmp"
export MSYS=winsymlinks:sys # Git Bash: symlinks it can read back

pass=0
fail=0
ok() { pass=$((pass + 1)); printf 'PASS %s\n' "$*"; }
bad() { fail=$((fail + 1)); printf 'FAIL %s\n' "$*"; }
check() { # description command...
    local d="$1"; shift
    if "$@"; then ok "$d"; else bad "$d"; fi
}
refused() { # description command... : must end non-zero
    local d="$1"; shift
    if "$@"; then bad "$d (it went through)"; else ok "$d"; fi
}
link() { readlink "$1" 2>/dev/null || true; }

rm -rf "$work"
mkdir -p "$TMPDIR"

check "install.sh parses (bash -n)" bash -n "$repo/tools/rover/pi/install.sh"

# a made-up program archive with the real scripts and templates, as roverStage lays them out
mk_bundle() { # build -> archive path
    local top="draupne-rover-$1" d="$work/stage-$1"
    mkdir -p "$d/$top/bin" "$d/$top/lib"
    cp "$repo/tools/rover/pi/rover-pi" "$d/$top/bin/rover-pi"
    cp "$repo/tools/rover/pi/install.sh" "$repo/tools/rover/pi/uninstall.sh" "$repo/tools/rover/pi/"*.service \
        "$repo/tools/rover/pi/draupne-rover.conf" "$repo/tools/rover/pi/"*.rules "$d/$top/"
    sed -i 's/\r$//' "$d/$top/bin/rover-pi" "$d/$top/"*.sh "$d/$top/"*.service "$d/$top/"*.conf "$d/$top/"*.rules
    chmod +x "$d/$top/bin/rover-pi" "$d/$top/"*.sh
    printf 'made up\n' > "$d/$top/lib/draupne-link-rover.jar"
    printf 'VERSION=9.9.9\nBUILD=%s\nJRE_VERSION=21.0.0+0\n' "$1" > "$d/$top/VERSION"
    tar -czf "$work/draupne-rover-$1.tar.gz" -C "$d" "$top"
    printf '%s' "$work/draupne-rover-$1.tar.gz"
}
old="$(mk_bundle 9.9.8-old)"
new="$(mk_bundle 9.9.9-new)"

root="$work/root"
opt="$root/opt/draupne-rover"
conf="$root/etc/draupne-rover.conf"
props="$root/var/lib/draupne-rover/rover.properties"
inst() { TEST_IN_DIALOUT=1 bash "$repo/tools/rover/pi/install.sh" --root "$root" --user pilot "$@"; }
camera='rtsp://192.168.144.25:8554/main.264'
fc='serial:/dev/serial/by-id/usb-ArduPilot_*-if00'

echo "== a Pi with an older rover program (the old flow: installed and started)"
inst --bundle "$old" > "$work/old.txt" 2>&1
check "old: current -> the old build" test "$(link "$opt/current")" = "releases/9.9.8-old"

echo "== phase 1: --no-start with the settings"
inst --bundle "$new" --no-start --name RoverBravo --port '' --camera "$camera" --fc "$fc" > "$work/p1.txt" 2>&1
rc=$?
check "phase 1 ends 0" test "$rc" -eq 0
check "phase 1: current -> the new build" test "$(link "$opt/current")" = "releases/9.9.9-new"
check "phase 1: the old build kept as previous" test "$(link "$opt/previous")" = "releases/9.9.8-old"
check "conf: NAME" grep -qx 'NAME=RoverBravo' "$conf"
check "conf: CAMERA_URL" grep -qxF "CAMERA_URL=$camera" "$conf"
check "conf: PORT empty (the program's own)" grep -qx 'PORT=' "$conf"
check "conf: FC (the pattern, not expanded)" grep -qxF "FC=$fc" "$conf"
check "conf: one NAME line" test "$(grep -c '^NAME=' "$conf")" -eq 1
check "conf: the comments kept" grep -q '^# CAMERA_URL' "$conf"
check "phase 1: nothing restarted" bash -c "! grep -q 'would: systemctl restart\|would: systemctl start' '$work/p1.txt'"
check "phase 1: the service not enabled" bash -c "! grep -q 'would: systemctl enable' '$work/p1.txt'"
check "phase 1: says it is not started" grep -q 'NOT started' "$work/p1.txt"
check "phase 1: no key in rover.properties yet" bash -c "! grep -q '^key=' '$props'"

echo "== --start without the link key: refused, nothing started"
refused "start without a key is refused" inst --start > "$work/s0.txt" 2>&1
check "start without a key: says the key is missing" grep -q 'no link key' "$work/s0.txt"
check "start without a key: nothing started" bash -c "! grep -q 'would: systemctl restart\|would: systemctl start\|would: systemctl enable' '$work/s0.txt'"

echo "== the key written (as the app does, by the login user), then --start"
printf 'key=made-up-link-key\n' >> "$props"
inst --start > "$work/s1.txt" 2>&1
rc=$?
check "start ends 0" test "$rc" -eq 0
check "start: enabled" grep -q 'would: systemctl enable draupne-rover' "$work/s1.txt"
check "start: restarted" grep -q 'would: systemctl restart draupne-rover' "$work/s1.txt"
check "start: the key is never printed" bash -c "! grep -q 'made-up-link-key' '$work/s1.txt' '$work/p1.txt'"

echo "== run twice: the same settings change nothing, the key stays"
cp "$conf" "$work/conf-before"
inst --bundle "$new" --no-start --name RoverBravo --port '' --camera "$camera" --fc "$fc" > "$work/p2.txt" 2>&1
check "twice: ends 0" test $? -eq 0
check "twice: conf the same" cmp -s "$conf" "$work/conf-before"
check "twice: the key kept" grep -qx 'key=made-up-link-key' "$props"
check "twice: nothing restarted" bash -c "! grep -q 'would: systemctl restart\|would: systemctl start' '$work/p2.txt'"
check "twice: settings unchanged said" grep -q 'Settings: unchanged' "$work/p2.txt"

echo "== another name: only NAME changes, the pilot's own lines stay"
printf 'ARGS=--x 1\n' >> "$conf"
inst --bundle "$new" --no-start --name RoverCharlie > "$work/p3.txt" 2>&1
check "rename: NAME" grep -qx 'NAME=RoverCharlie' "$conf"
check "rename: one NAME line" test "$(grep -c '^NAME=' "$conf")" -eq 1
check "rename: CAMERA_URL kept" grep -qxF "CAMERA_URL=$camera" "$conf"
check "rename: ARGS kept" grep -qx 'ARGS=--x 1' "$conf"

echo "== bad values are refused before anything changes"
cp "$conf" "$work/conf-before"
refused "a name with a space" inst --bundle "$new" --no-start --name 'Rover Bravo'
refused "a port out of range" inst --bundle "$new" --no-start --port 70000
refused "a port that is not a number" inst --bundle "$new" --no-start --port 12a
refused "a camera with a space" inst --bundle "$new" --no-start --camera 'rtsp://x y'
refused "a camera with a quote" inst --bundle "$new" --no-start --camera "rtsp://x'y"
refused "an FC with a semicolon" inst --bundle "$new" --no-start --fc 'serial:/dev/x;reboot'
refused "--name without a value" inst --bundle "$new" --no-start --name
refused "--start with --no-start" inst --start --no-start
check "bad values: conf unchanged" cmp -s "$conf" "$work/conf-before"

echo "== a fresh Pi: no conf yet, settings in the first one"
root2="$work/root2"
TEST_IN_DIALOUT=1 bash "$repo/tools/rover/pi/install.sh" --root "$root2" --user pilot --bundle "$new" --no-start --name RoverDelta --port 7001 > "$work/f1.txt" 2>&1
check "fresh: conf made" test -f "$root2/etc/draupne-rover.conf"
check "fresh: NAME" grep -qx 'NAME=RoverDelta' "$root2/etc/draupne-rover.conf"
check "fresh: PORT" grep -qx 'PORT=7001' "$root2/etc/draupne-rover.conf"
check "fresh: the default FC kept" grep -qxF "FC=$fc" "$root2/etc/draupne-rover.conf"
check "fresh: manifest notes the conf" grep -qx 'file conf' "$root2/opt/draupne-rover/install.manifest"
check "fresh: nothing started, not enabled" bash -c "! grep -q 'would: systemctl restart\|would: systemctl start\|would: systemctl enable' '$work/f1.txt'"

echo "== user mode: the same two phases"
uroot="$work/root-user"
uhome="$uroot/home/pilot"
inst_u() { TEST_LINGER=0 TEST_IN_DIALOUT=1 bash "$repo/tools/rover/pi/install.sh" --root "$uroot" --user-mode --user pilot "$@"; }
inst_u --bundle "$new" --no-start --name RoverEcho --camera "$camera" > "$work/u1.txt" 2>&1
check "user phase 1 ends 0" test $? -eq 0
check "user: conf in ~/.config with NAME" grep -qx 'NAME=RoverEcho' "$uhome/.config/draupne-rover.conf"
check "user: linger turned on in phase 1" grep -q 'would: loginctl enable-linger pilot' "$work/u1.txt"
check "user phase 1: nothing started, not enabled" bash -c "! grep -q 'would: systemctl --user restart\|would: systemctl --user start\|would: systemctl --user enable' '$work/u1.txt'"
refused "user: start without a key is refused" inst_u --start > "$work/u-s0.txt" 2>&1
printf 'key=made-up-link-key\n' >> "$uhome/draupne-rover/state/rover.properties"
inst_u --start > "$work/u-s1.txt" 2>&1
check "user start ends 0" test $? -eq 0
check "user start: enabled and restarted" bash -c "grep -q 'would: systemctl --user enable draupne-rover' '$work/u-s1.txt' && grep -q 'would: systemctl --user restart draupne-rover' '$work/u-s1.txt'"
check "user: no sudo, apt anywhere" bash -c "! grep -q 'sudo \|apt-get' '$work/u1.txt' '$work/u-s1.txt'"

echo "== the old flow without the new arguments still starts (deploy.ps1)"
root3="$work/root3"
TEST_IN_DIALOUT=1 bash "$repo/tools/rover/pi/install.sh" --root "$root3" --user pilot --bundle "$new" > "$work/d1.txt" 2>&1
check "old flow: restarted as before" grep -q 'would: systemctl restart draupne-rover' "$work/d1.txt"
check "old flow: conf with the defaults (NAME empty)" grep -qx 'NAME=' "$root3/etc/draupne-rover.conf"

echo
echo "$pass passed, $fail failed (outputs in $work)"
((fail == 0))
