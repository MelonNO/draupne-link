#!/usr/bin/env bash
# DRAUPNE Link rover: installs (or updates) the rover program on this Pi as the service draupne-rover.
# Runs ON the Pi, as root (sudo). Safe to run again: it only changes what is not as it should be.
#
#   sudo ./install.sh --user <login> [--bundle draupne-rover-<ver>.tar.gz] [--jre draupne-rover-jre-<ver>.tar.gz]
#                                     (--jre only as a fallback: Java normally comes from apt, openjdk-21-jre-headless)
#   ./install.sh --user-mode [--bundle ...]   NO root at all: the login user's own service (see below)
#   sudo ./install.sh --rollback          back to the release before the current one (add --user-mode for that mode)
#   sudo ./install.sh --status            what is installed, the service, the last log lines
#   ./install.sh --dry-run ...            says what it would do, changes nothing
#   ... --name N --port P --camera URL --fc FC   these settings into the conf (others kept; '' empties one)
#   ... --no-start   install all, start nothing, the service not enabled; then the key, then:
#   sudo ./install.sh --start             enabled and started - refused while rover.properties has no key=
# Without --bundle the newest program archive next to this script is taken.
# What it changes on the Pi (uninstall.sh takes exactly these back, from /opt/draupne-rover/install.manifest):
#   /opt/draupne-rover/releases/<build>, current -> releases/<build>, previous -> the one before, jre/
#   /var/lib/draupne-rover               the program's own folder (owned by the service user)
#   /etc/draupne-rover.conf              settings, made with defaults when absent; only --name/--port/--camera/--fc
#                                        change keys in it (each its own line), the rest is never overwritten
#   /etc/systemd/system/draupne-rover.service   enabled, restarted when anything changed
#   /etc/udev/rules.d/70-draupne-rover-modemmanager.rules   only when ModemManager is installed
#   the service user into the group dialout (when not in it yet); the packages openjdk-21-jre-headless (when there is
#   no Java 21) and ffmpeg (when missing); with --jre: /opt/draupne-rover/jre, a bundled Temurin runtime
#
# --user-mode (a Pi whose sudo asks for a password): nothing as root, refused when run as root.
#   ~/draupne-rover/releases/<build>, current, previous (jre/ with --jre), ~/draupne-rover/state (700, rover.properties
#   600), ~/.config/draupne-rover.conf, ~/.config/systemd/user/draupne-rover.service (systemctl --user), and
#   'loginctl enable-linger' so it runs without a login. No apt, no groups, no udev: what is missing is said with the
#   exact command the Pi's owner must run.
#
# Test switch (never on the Pi): --root <dir> puts every path under <dir> and only prints system commands.
set -euo pipefail

SERVICE=draupne-rover
UDEV_NAME=70-draupne-rover-modemmanager.rules
HERE="$(cd "$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")" && pwd)"

DRY=0      # --dry-run: print every change instead of making it
FAKE=0     # --root: file changes under ROOT, system commands only printed
ROOT=""
CHANGED=0  # anything that needs the service restarted
USERMODE=0 # --user-mode: the login user's own service, nothing as root
NOSTART=0  # --no-start: installed, nothing started, the service not enabled (the key comes next, then --start)
declare -A WANT=()  # --name/--port/--camera/--fc: conf key -> value to set
WANT_ORDER=()
SC=(systemctl)
WARNINGS=()

say() { printf '%s\n' "$*"; }
warn() { printf 'WARNING: %s\n' "$*" >&2; WARNINGS+=("$*"); }
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

# a change to files: printed in --dry-run
act() {
    if ((DRY)); then say "  would: $*"; else "$@"; fi
}
# a change to the system (services, packages, users, ownership): printed in --dry-run and --root
sys() {
    if ((DRY || FAKE)); then say "  would: $*"; else "$@"; fi
}

usage() {
    sed -n '2,23p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

set_paths() {
    if ((USERMODE)); then
        local home="$HOME"
        ((FAKE)) && home="$ROOT/home/$USER_NAME"
        OPT="$home/draupne-rover"
        STATE="$OPT/state"
        CONF="$home/.config/draupne-rover.conf"
        UNIT="$home/.config/systemd/user/$SERVICE.service"
        UDEV=""
        SC=(systemctl --user)
    else
        OPT="$ROOT/opt/draupne-rover"
        STATE="$ROOT/var/lib/draupne-rover"
        CONF="$ROOT/etc/draupne-rover.conf"
        UNIT="$ROOT/etc/systemd/system/$SERVICE.service"
        UDEV="$ROOT/etc/udev/rules.d/$UDEV_NAME"
        SC=(systemctl)
    fi
    MANIFEST="$OPT/install.manifest"
}

# the service's log: in user mode the user's journal, or (a volatile journal keeps no per-user files) the system
# journal's lines of this user service
service_log() { # journalctl options...
    if ((!USERMODE)); then journalctl -u "$SERVICE" "$@"; return; fi
    if journalctl --user -u "$SERVICE" -n 1 --no-pager -q 2>/dev/null | grep -q .; then
        journalctl --user -u "$SERVICE" "$@"
    else
        journalctl "_SYSTEMD_USER_UNIT=$SERVICE.service" "$@"
    fi
}

# user mode: what needs root is not done - said with the exact command, and stopped where the program cannot run
user_prereqs() {
    local missing=()
    if [[ -n "$JRE" ]]; then install_bundled_jre; fi
    if system_java_ok; then
        say "Java: the system's java is 21 or newer."
    elif [[ -f "$OPT/jre/bin/java" ]] || { ((DRY)) && [[ -n "$JRE" ]]; }; then
        say "Java: the bundled runtime in $OPT/jre (the system has no Java 21)."
    else
        missing+=(openjdk-21-jre-headless)
    fi
    if have_ffmpeg; then say "ffmpeg is installed."; else missing+=(ffmpeg); fi
    if ((${#missing[@]})); then
        die "user mode installs no packages - the Pi's owner must run:  sudo apt-get install -y ${missing[*]}   (or deploy with -WithJre for Java)"
    fi
    if group_exists dialout && ! user_in_group "$USER_NAME" dialout; then
        warn "$USER_NAME is not in the group dialout: no Pixhawk on USB until the Pi's owner runs  sudo usermod -aG dialout $USER_NAME  and the Pi restarts"
    fi
    if have_modemmanager; then
        warn "ModemManager is installed and user mode writes no udev rule: it may hold the Pixhawk's port for a while after plugging in. The Pi's owner can run:  sudo cp $OPT/current/$UDEV_NAME /etc/udev/rules.d/ && sudo udevadm control --reload-rules"
    fi
}

lingering() {
    if ((FAKE)); then [[ "${TEST_LINGER:-0}" == 1 ]]; return; fi
    [[ "$(loginctl show-user "$USER_NAME" -p Linger --value 2>/dev/null)" == yes ]]
}

# user mode: the user's services run from boot, without a login
setup_linger() {
    if lingering; then say "Linger is on for $USER_NAME (the service runs without a login)."; return 0; fi
    say "Turning linger on for $USER_NAME (loginctl enable-linger), so the service runs from boot without a login"
    sys loginctl enable-linger "$USER_NAME" || true
    manifest_add "linger $USER_NAME"
    if ((!DRY && !FAKE)) && ! lingering; then
        die "linger is still off: the service would stop at logout and not start at boot. The Pi's owner must run:  sudo loginctl enable-linger $USER_NAME"
    fi
}

# ------------------------------------------------------------------ what the system has (stand-ins under --root)
have_cmd() { command -v "$1" >/dev/null 2>&1; }
have_ffmpeg() {
    if ((FAKE)); then [[ "${TEST_HAVE_FFMPEG:-1}" == 1 ]]; else have_cmd ffmpeg; fi
}
have_modemmanager() {
    if ((FAKE)); then [[ "${TEST_HAVE_MM:-0}" == 1 ]]; return; fi
    have_cmd systemctl && systemctl list-unit-files ModemManager.service 2>/dev/null | grep -q '^ModemManager\.service'
}
group_exists() {
    if ((FAKE)); then return 0; fi
    getent group "$1" >/dev/null 2>&1
}
user_in_group() { # user group
    if ((FAKE)); then [[ "${TEST_IN_DIALOUT:-0}" == 1 ]]; return; fi
    id -nG "$1" 2>/dev/null | tr ' ' '\n' | grep -qx "$2"
}

# ------------------------------------------------------------------ the manifest: what install.sh added
manifest_has() { [[ -f "$MANIFEST" ]] && grep -qxF -- "$1" "$MANIFEST"; }
manifest_add() {
    manifest_has "$1" && return 0
    if ((DRY)); then say "  would note in the manifest: $1"; return 0; fi
    mkdir -p "$(dirname "$MANIFEST")"
    printf '%s\n' "$1" >> "$MANIFEST"
}

# a file written only when its content differs; returns 0 when it changed
put_file() { # path mode content
    local path="$1" mode="$2" content="$3"
    if [[ -f "$path" ]] && [[ "$(cat "$path")" == "$content" ]]; then return 1; fi
    if ((DRY)); then say "  would write $path"; return 0; fi
    mkdir -p "$(dirname "$path")"
    printf '%s\n' "$content" > "$path.new"
    chmod "$mode" "$path.new"
    mv -f "$path.new" "$path"
    return 0
}

# atomically points link at target (relative)
point() { # link target
    local link="$1" target="$2"
    if [[ -L "$link" && "$(readlink "$link")" == "$target" ]]; then return 0; fi
    act ln -sfn "$target" "$link.new"
    act mv -fT "$link.new" "$link"
}

kv() { # file key -> value of key=value
    sed -n "s/^$2=//p" "$1" | head -n 1 | tr -d '\r'
}

# ------------------------------------------------------------------ settings given as arguments (the app's Pi install)
# a value checked before anything changes: no spaces, quotes or shell characters (the conf is read as data, the values
# go into the program's command line); '' empties a key (PORT empty: the program's own)
want_setting() { # conf-key value
    local key="$1" v="$2"
    local re_name='^[A-Za-z0-9_-]{0,32}$' re_port='^[0-9]{1,5}$' re_url='^[A-Za-z0-9._~:/?#@!&()*+,;=%-]*$' re_fc='^[A-Za-z0-9._:/*?@+-]*$'
    case "$key" in
        NAME) [[ "$v" =~ $re_name ]] || die "not a rover name: '$v' (letters, digits, - and _)" ;;
        PORT) [[ -z "$v" ]] || { [[ "$v" =~ $re_port ]] && ((10#$v >= 1 && 10#$v <= 65535)); } || die "not a port: '$v' (1 to 65535, or '' for the program's own)" ;;
        CAMERA_URL) [[ "$v" =~ $re_url ]] || die "not a camera address: '$v' (no spaces or quotes)" ;;
        FC) [[ "$v" =~ $re_fc ]] || die "not a flight controller port: '$v'" ;;
        *) die "no such setting: $key" ;;
    esac
    [[ -n "${WANT[$key]+set}" ]] || WANT_ORDER+=("$key")
    WANT["$key"]="$v"
}

has_key() { # rover.properties -> 0 when it holds a link key
    [[ -f "$1" ]] && grep -q '^[[:space:]]*key[[:space:]]*[=:][[:space:]]*[^[:space:]]' "$1"
}

# the settings given into the conf: each key's first line replaced (later ones of that key dropped), a missing key
# added at the end; comments and the other keys stay as they are
apply_settings() {
    ((${#WANT_ORDER[@]})) || return 0
    local line key out="" done_keys=" " k changed=()
    if [[ -f "$CONF" ]]; then
        while IFS= read -r line || [[ -n "$line" ]]; do
            line="${line%$'\r'}"
            key=""
            [[ "$line" =~ ^[[:space:]]*([A-Z_]+)[[:space:]]*= ]] && key="${BASH_REMATCH[1]}"
            if [[ -n "$key" && -n "${WANT[$key]+set}" ]]; then
                [[ "$done_keys" == *" $key "* ]] && continue
                done_keys+="$key "
                [[ "$line" == "$key=${WANT[$key]}" ]] || changed+=("$key")
                line="$key=${WANT[$key]}"
            fi
            out+="$line"$'\n'
        done < "$CONF"
    fi
    for k in "${WANT_ORDER[@]}"; do
        if [[ "$done_keys" != *" $k "* ]]; then
            out+="$k=${WANT[$k]}"$'\n'
            changed+=("$k")
        fi
    done
    if ((${#changed[@]} == 0)); then
        say "Settings: unchanged ($(for k in "${WANT_ORDER[@]}"; do printf '%s=%s ' "$k" "${WANT[$k]}"; done | sed 's/ $//'))."
        return 0
    fi
    put_file "$CONF" 644 "${out%$'\n'}" || true
    for k in "${changed[@]}"; do say "Settings: $k=${WANT[$k]}"; done
    CHANGED=1
}

# ------------------------------------------------------------------ steps
check_user() {
    [[ -n "$USER_NAME" ]] || die "no service user: pass --user <login> (the Pi's login user)"
    [[ "$USER_NAME" =~ ^[a-z_][a-z0-9_-]{0,31}$ ]] || die "not a user name: $USER_NAME"
    [[ "$USER_NAME" != root ]] || die "the service must not run as root: pass --user <login>"
    if ((!FAKE)); then id -u "$USER_NAME" >/dev/null 2>&1 || die "no such user on this Pi: $USER_NAME"; fi
}

find_archive() { # pattern-prefix exclude -> newest matching file next to this script
    local prefix="$1" exclude="$2" f newest=""
    for f in "$HERE"/"$prefix"*.tar.gz; do
        [[ -f "$f" ]] || continue
        [[ -n "$exclude" && "$(basename "$f")" == $exclude* ]] && continue
        if [[ -z "$newest" || "$f" -nt "$newest" ]]; then newest="$f"; fi
    done
    printf '%s' "$newest"
}

# unpacks the program archive into releases/<build>; sets NEW_BUILD and NEW_REL
unpack_release() {
    [[ -n "$BUNDLE" ]] || BUNDLE="$(find_archive draupne-rover- draupne-rover-jre-)"
    [[ -n "$BUNDLE" && -f "$BUNDLE" ]] || die "no program archive (draupne-rover-<version>.tar.gz) given or next to $HERE"
    say "Program archive: $BUNDLE"
    act mkdir -p "$OPT/releases"
    act chmod 755 "$OPT" "$OPT/releases" # the service user must get in, whatever root's umask
    # first into a temporary folder: what it is (VERSION), the templates read from there (SRC)
    UNPACK_TMP="$(mktemp -d "${TMPDIR:-/tmp}/draupne-rover-unpack.XXXXXX")"
    local tmp="$UNPACK_TMP"
    tar --no-same-owner -xzf "$BUNDLE" -C "$tmp" --strip-components=1 || die "the program archive is damaged: $BUNDLE"
    SRC="$tmp"
    [[ -f "$tmp/VERSION" && -x "$tmp/bin/rover-pi" ]] || die "not a rover program archive (no VERSION or bin/rover-pi): $BUNDLE"
    compgen -G "$tmp/lib/*.jar" >/dev/null || die "the program archive has no lib/*.jar: $BUNDLE"
    if grep -lq $'\r' "$tmp/bin/rover-pi" "$tmp"/*.sh 2>/dev/null; then die "the archive's scripts have Windows line ends (CR): rebuild it"; fi
    NEW_BUILD="$(kv "$tmp/VERSION" BUILD)"
    [[ "$NEW_BUILD" =~ ^[A-Za-z0-9._+-]+$ ]] || die "bad BUILD in the archive's VERSION: '$NEW_BUILD'"
    NEW_REL="$OPT/releases/$NEW_BUILD"
    WANT_JRE="$(kv "$tmp/VERSION" JRE_VERSION)"
    WANT_JRE_SHA="$(kv "$tmp/VERSION" JRE_SHA256)"
    if [[ -f "$NEW_REL/.complete" ]]; then
        say "Release $NEW_BUILD is already unpacked."
        return 0
    fi
    say "Unpacking release $NEW_BUILD"
    local incoming="$OPT/releases/.incoming-$NEW_BUILD"
    act rm -rf "$incoming"
    act mkdir -p "$incoming"
    act tar --no-same-owner -xzf "$BUNDLE" -C "$incoming" --strip-components=1
    act chmod -R u=rwX,go=rX "$incoming"
    act touch "$incoming/.complete"
    act rm -rf "$NEW_REL"
    act mv -T "$incoming" "$NEW_REL"
    CHANGED=1
}

java_major() { # the major version of the java given, or nothing
    "$1" -version 2>&1 | awk -F'"' '/version/ {split($2, v, "."); print (v[1] == "1" ? v[2] : v[1]); exit}'
}
system_java_ok() {
    if ((FAKE)); then [[ "${TEST_HAVE_JAVA:-1}" == 1 ]]; return; fi
    have_cmd java || return 1
    local m
    m="$(java_major java || true)"
    [[ "$m" =~ ^[0-9]+$ && "$m" -ge 21 ]]
}

apt_install() { # package -> 0 when installed (offline: a warning, 1)
    local pkg="$1"
    say "Installing $pkg (apt) ..."
    if ((DRY || FAKE)); then
        say "  would: apt-get install -y --no-install-recommends $pkg"
        manifest_add "package $pkg"
        return 0
    fi
    # (waits up to 2 min for apt's lock: a desktop's updater may hold it)
    local apt=(env DEBIAN_FRONTEND=noninteractive apt-get -y -q -o DPkg::Lock::Timeout=120
        -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold)
    if timeout 900 "${apt[@]}" install --no-install-recommends "$pkg" \
        || { timeout 300 "${apt[@]}" update && timeout 900 "${apt[@]}" install --no-install-recommends "$pkg"; }; then
        manifest_add "package $pkg"
        say "$pkg installed."
        return 0
    fi
    return 1
}

# Java 21: the system's (apt, gets Debian's security updates); the bundled Temurin runtime only when its archive is
# given (deploy.ps1 -WithJre) - it is then unpacked into /opt/draupne-rover/jre when missing or of another version, and
# the launcher takes it only while the system has no Java 21
install_java() {
    if [[ -n "$JRE" ]]; then install_bundled_jre; fi
    if system_java_ok; then
        say "Java: the system's java is 21 or newer."
    elif [[ -f "$OPT/jre/bin/java" ]] || { ((DRY)) && [[ -n "$JRE" ]]; }; then
        say "Java: the bundled runtime in $OPT/jre (the system has no Java 21)."
    elif apt_install openjdk-21-jre-headless; then
        CHANGED=1
    else
        die "no Java 21: apt could not install openjdk-21-jre-headless (offline?) and no runtime archive was given (deploy.ps1 -WithJre)"
    fi
}

install_bundled_jre() {
    local have=""
    [[ -f "$OPT/jre/.draupne-jre" ]] && have="$(kv "$OPT/jre/.draupne-jre" VERSION)"
    if [[ -n "$WANT_JRE" && "$have" == "$WANT_JRE" ]]; then
        say "Bundled Java runtime $have is installed."
        return 0
    fi
    [[ -f "$JRE" ]] || die "no such Java runtime archive: $JRE"
    say "Java runtime archive: $JRE"
    local sum
    sum="$(sha256sum "$JRE" | awk '{print $1}')"
    if [[ -n "$WANT_JRE_SHA" && "$sum" != "$WANT_JRE_SHA" ]]; then
        die "the Java runtime archive's SHA-256 is $sum, the release expects $WANT_JRE_SHA - damaged or the wrong file"
    fi
    say "Unpacking Java runtime ${WANT_JRE:-?} (SHA-256 checked)"
    act rm -rf "$OPT/jre.new" "$OPT/jre.old"
    act mkdir -p "$OPT/jre.new"
    act tar --no-same-owner -xzf "$JRE" -C "$OPT/jre.new" --strip-components=1
    act chmod -R u=rwX,go=rX "$OPT/jre.new"
    if ((!DRY)); then
        [[ -f "$OPT/jre.new/bin/java" ]] || die "the Java runtime archive has no bin/java"
        if ((!FAKE)); then "$OPT/jre.new/bin/java" -version >/dev/null 2>&1 || die "the unpacked Java runtime does not run on this machine ($(uname -m))"; fi
        printf 'VERSION=%s\nSHA256=%s\n' "${WANT_JRE:-unknown}" "$sum" > "$OPT/jre.new/.draupne-jre"
    fi
    if [[ -d "$OPT/jre" ]]; then act mv -T "$OPT/jre" "$OPT/jre.old"; fi
    act mv -T "$OPT/jre.new" "$OPT/jre"
    act rm -rf "$OPT/jre.old"
    CHANGED=1
}

install_ffmpeg() {
    if have_ffmpeg; then say "ffmpeg is installed."; return 0; fi
    apt_install ffmpeg         || warn "ffmpeg could not be installed (offline?): no camera until 'sudo apt-get install ffmpeg'"
}

setup_groups() {
    if ! group_exists dialout; then warn "no group dialout on this system"; return 0; fi
    if user_in_group "$USER_NAME" dialout; then
        say "$USER_NAME is in the group dialout."
    else
        say "Adding $USER_NAME to the group dialout (the Pixhawk's serial port)"
        sys usermod -aG dialout "$USER_NAME"
        manifest_add "group dialout $USER_NAME"
    fi
}

setup_modemmanager() {
    if ! have_modemmanager; then
        say "ModemManager is not installed: nothing to keep off the Pixhawk's port."
        return 0
    fi
    local rules
    rules="$(cat "$SRC/$UDEV_NAME")"
    if put_file "$UDEV" 644 "$rules"; then
        say "ModemManager told to leave flight controllers' USB ports alone: $UDEV"
        manifest_add "file $UDEV_NAME"
        sys udevadm control --reload-rules
        sys udevadm trigger --action=change --subsystem-match=tty
    else
        say "ModemManager rule in place."
        manifest_add "file $UDEV_NAME"
    fi
}

setup_state_and_conf() {
    if [[ ! -d "$STATE" ]]; then
        say "Making the program's folder $STATE"
        act mkdir -p "$STATE"
        manifest_add "dir state"
    fi
    if ((USERMODE)); then
        act chmod 700 "$STATE"
    else
        sys chown "$USER_NAME:" "$STATE"
        act chmod 750 "$STATE"
    fi
    # the rover program's own settings beside its state: the link key goes here, readable by the service user only
    local props="$STATE/rover.properties"
    if [[ ! -e "$props" ]]; then
        say "Making $props (for the link key: tools/rover/pi-linkkey.ps1)"
        put_file "$props" 600 "# DRAUPNE Link rover program, read at each start (its command line wins). Readable by $USER_NAME only.
# key   the pilot's link key, as on the PC - tools/rover/pi-linkkey.ps1 on the PC writes it from the PC's settings
#key=" || true
        ((USERMODE)) || sys chown "$USER_NAME:" "$props"
    fi
    # (--no-start: the key comes next, before --start - nothing to warn of)
    if ((!DRY && !FAKE && !NOSTART)) && [[ -f "$props" ]] && ! has_key "$props"; then
        warn "no link key in $props: the rover program will not start until it has one (tools/rover/pi-linkkey.ps1 -Pi ...)"
    fi
    if [[ -e "$CONF" ]]; then
        say "Settings: $CONF (kept as it is)"
    else
        say "Settings: making $CONF with the defaults"
        local defaults
        defaults="$(cat "$SRC/draupne-rover.conf")"
        put_file "$CONF" 644 "$defaults" || true
        manifest_add "file conf"
        CHANGED=1
    fi
    apply_settings
}

setup_unit() {
    local groups=() g
    local template unit
    if ((USERMODE)); then
        unit="$(cat "$SRC/$SERVICE-user.service")"
    else
        for g in dialout video; do
            if group_exists "$g"; then groups+=("$g"); fi
        done
        template="$(cat "$SRC/$SERVICE.service")"
        unit="${template//@USER@/$USER_NAME}"
    fi
    if ((USERMODE)); then
        :
    elif ((${#groups[@]})); then
        unit="$(printf '%s\n' "$unit" | sed "s/^SupplementaryGroups=.*/SupplementaryGroups=${groups[*]}/")"
    else
        unit="$(printf '%s\n' "$unit" | sed '/^SupplementaryGroups=/d')"
    fi
    if put_file "$UNIT" 644 "$unit"; then
        say "Service file written: $UNIT"
        CHANGED=1
        sys "${SC[@]}" daemon-reload
    fi
    manifest_add "unit $SERVICE"
    # --no-start: not enabled either - a restart of the Pi before the key is there would start it (2 Dec: it then
    # restarted in a loop without a key); --start enables it
    ((NOSTART)) && return 0
    enable_unit
}

enable_unit() {
    if ((FAKE || DRY)) || ! "${SC[@]}" is-enabled --quiet "$SERVICE" 2>/dev/null; then
        sys "${SC[@]}" enable "$SERVICE"
    fi
}

# current -> the new release, previous -> the one before; older releases removed
switch_release() {
    local cur=""
    [[ -L "$OPT/current" ]] && cur="$(readlink "$OPT/current")"
    local want="releases/$NEW_BUILD"
    if [[ "$cur" == "$want" ]]; then
        say "Current release: $NEW_BUILD (unchanged)"
    else
        if [[ -n "$cur" ]]; then point "$OPT/previous" "$cur"; fi
        point "$OPT/current" "$want"
        say "Current release: $NEW_BUILD${cur:+ (previous: ${cur#releases/})}"
        CHANGED=1
    fi
    prune_releases
}

prune_releases() {
    local keep_cur="" keep_prev="" d name
    [[ -L "$OPT/current" ]] && keep_cur="$(readlink "$OPT/current")"
    [[ -L "$OPT/previous" ]] && keep_prev="$(readlink "$OPT/previous")"
    ((DRY)) && keep_cur="releases/$NEW_BUILD"
    for d in "$OPT"/releases/* "$OPT"/releases/.incoming-*; do
        [[ -d "$d" ]] || continue
        name="releases/$(basename "$d")"
        [[ "$name" == "$keep_cur" || "$name" == "$keep_prev" ]] && continue
        say "Removing old release $(basename "$d")"
        act rm -rf "$d"
    done
}

restart_service() {
    if ((CHANGED)); then
        say "Restarting $SERVICE"
        sys "${SC[@]}" restart "$SERVICE"
    elif ((FAKE || DRY)) || ! "${SC[@]}" is-active --quiet "$SERVICE"; then
        say "Starting $SERVICE"
        sys "${SC[@]}" start "$SERVICE"
    else
        say "Nothing changed: $SERVICE left running."
    fi
}

# the service's state and its last log lines; returns 3 when it is not running after a few seconds
report() {
    if ((DRY || FAKE)); then say "  would: ${SC[*]} status $SERVICE; the last 20 log lines"; return 0; fi
    local i
    for i in 1 2 3 4 5 6; do
        "${SC[@]}" is-active --quiet "$SERVICE" && break
        sleep 1
    done
    sleep 2
    say ""
    say "---- ${SC[*]} status $SERVICE"
    "${SC[@]}" --no-pager --lines=0 status "$SERVICE" || true
    say ""
    say "---- the last 20 log lines"
    service_log -n 20 --no-pager -o short-iso || true
    say ""
    if "${SC[@]}" is-active --quiet "$SERVICE"; then
        say "OK: $SERVICE is running ($(readlink "$OPT/current" 2>/dev/null | sed 's#releases/##'))."
        return 0
    fi
    say "NOT RUNNING: $SERVICE is $("${SC[@]}" is-active "$SERVICE" 2>/dev/null || true) - see the log above."
    return 3
}

rollback() {
    [[ -L "$OPT/previous" ]] || die "no previous release to go back to"
    local cur prev
    cur="$(readlink "$OPT/current" 2>/dev/null || true)"
    prev="$(readlink "$OPT/previous")"
    [[ -f "$OPT/$prev/.complete" ]] || die "the previous release $prev is incomplete"
    say "Rolling back: ${cur#releases/} -> ${prev#releases/}"
    point "$OPT/current" "$prev"
    [[ -n "$cur" ]] && point "$OPT/previous" "$cur"
    sys "${SC[@]}" restart "$SERVICE"
}

# --start (after --no-start and the key): enabled and started; never without the link key (2 Dec 2026: the service then
# restarted in a loop and the install hung), never without an install and its settings
start_now() {
    [[ -L "$OPT/current" ]] || die "nothing installed in $OPT: install first"
    [[ -f "$CONF" ]] || die "no settings file $CONF: install first"
    local props="$STATE/rover.properties"
    has_key "$props" || die "no link key in $props: not started (the setup's INSTALL writes it; by hand: tools/rover/pi-linkkey.ps1)"
    enable_unit
    say "Starting $SERVICE ($(readlink "$OPT/current" | sed 's#releases/##'))"
    sys "${SC[@]}" restart "$SERVICE"
}

status() {
    say "Installed in $OPT:"
    say "  current:  $(readlink "$OPT/current" 2>/dev/null | sed 's#releases/##' || echo none)"
    say "  previous: $(readlink "$OPT/previous" 2>/dev/null | sed 's#releases/##' || echo none)"
    say "  java:     $( [[ -f "$OPT/jre/.draupne-jre" ]] && kv "$OPT/jre/.draupne-jre" VERSION || echo 'none bundled')"
    say "  settings: $CONF"
    say "  mode:     $( ((USERMODE)) && echo "user (systemctl --user)" || echo system)"
}

main() {
    local mode=install
    USER_NAME="${SUDO_USER:-}"
    BUNDLE=""
    JRE=""
    while (($#)); do
        case "$1" in
            --user) USER_NAME="${2:?--user needs a name}"; shift 2 ;;
            --user-mode) USERMODE=1; shift ;;
            --bundle) BUNDLE="${2:?--bundle needs a file}"; shift 2 ;;
            --jre) JRE="${2:?--jre needs a file}"; shift 2 ;;
            --rollback) mode=rollback; shift ;;
            --status) mode=status; shift ;;
            --start) mode=start; shift ;;
            --no-start) NOSTART=1; shift ;;
            --name|--port|--camera|--fc)
                (($# >= 2)) || die "$1 needs a value ('' empties it)"
                case "$1" in --name) want_setting NAME "$2" ;; --port) want_setting PORT "$2" ;;
                    --camera) want_setting CAMERA_URL "$2" ;; --fc) want_setting FC "$2" ;; esac
                shift 2 ;;
            --dry-run) DRY=1; shift ;;
            --root) FAKE=1; ROOT="$(mkdir -p "${2:?--root needs a folder}" && cd "$2" && pwd)"; shift 2 ;;
            -h|--help) usage; exit 0 ;;
            *) die "unknown argument: $1 (--help)" ;;
        esac
    done
    if ((USERMODE)); then
        if ((!FAKE)); then
            [[ "$(id -u)" != 0 ]] || die "--user-mode is for the login user, not root: run it without sudo"
            local me
            me="$(id -un)"
            [[ -z "$USER_NAME" || "$USER_NAME" == "$me" ]] || die "--user-mode installs for the user running it ($me), not $USER_NAME"
            USER_NAME="$me"
        fi
        [[ -n "$USER_NAME" ]] || die "no user (--user)"
    fi
    if [[ "$mode" != install ]]; then
        ((!NOSTART)) || die "--no-start goes with an install, not with --$mode"
        ((${#WANT_ORDER[@]} == 0)) || die "the settings go with an install, not with --$mode"
    fi
    set_paths
    UNPACK_TMP=""
    trap 'if [[ -n "$UNPACK_TMP" ]]; then rm -rf "$UNPACK_TMP"; fi' EXIT
    if ((!DRY && !FAKE && !USERMODE)) && [[ "$(id -u)" != 0 ]]; then die "run it as root: sudo $0 ... (or --user-mode: no root at all)"; fi
    ((USERMODE)) && say "USER MODE: the service of $USER_NAME, nothing as root."
    ((DRY)) && say "DRY RUN: nothing is changed."
    ((FAKE)) && say "TEST ROOT $ROOT: files there, system commands only printed."

    # one install at a time
    if ((!DRY)) && have_cmd flock; then
        mkdir -p "$OPT"
        exec 9>"$OPT/.lock"
        flock -w 60 9 || die "another install.sh is running"
    fi

    case "$mode" in
        rollback) rollback; report; return ;;
        status) status; ((FAKE || DRY)) || report || true; return 0 ;;
        start) start_now; report; return ;;
    esac

    check_user
    unpack_release
    if ((USERMODE)); then
        user_prereqs
    else
        install_java
        install_ffmpeg
        setup_groups
        setup_modemmanager
    fi
    setup_state_and_conf
    setup_unit
    ((USERMODE)) && setup_linger
    switch_release
    local rc=0
    if ((NOSTART)); then
        say "Installed, NOT started (--no-start): the link key next, then install.sh --start."
    else
        restart_service
        report || rc=$?
    fi
    if ((${#WARNINGS[@]})); then
        say ""
        say "Warnings:"
        printf '  - %s\n' "${WARNINGS[@]}"
    fi
    return "$rc"
}

main "$@"
