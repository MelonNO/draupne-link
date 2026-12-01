#!/usr/bin/env bash
# DRAUPNE Link rover: removes exactly what install.sh added (its list: /opt/draupne-rover/install.manifest), and says
# each thing it removes or keeps.
#
#   sudo /opt/draupne-rover/current/uninstall.sh [--keep-conf] [--keep-state] [--keep-packages] [--dry-run]
#   ~/draupne-rover/current/uninstall.sh [...]     the user mode's install (install.sh --user-mode): no sudo. Run
#                                                   without root, it is always the user mode; --user-mode says so too.
#
#   --keep-conf      leave /etc/draupne-rover.conf (it is printed before removal otherwise)
#   --keep-state     leave /var/lib/draupne-rover (the program's own files)
#   --keep-packages  leave the packages install.sh installed (ffmpeg, openjdk-21-jre-headless)
# Never removed: what was there before install.sh (a conf file someone wrote, packages already installed, the user's
# membership in dialout), and the packages' dependencies ('sudo apt autoremove' frees those).
# Test switch (never on the Pi): --root <dir> as in install.sh.
set -euo pipefail

SERVICE=draupne-rover
UDEV_NAME=70-draupne-rover-modemmanager.rules
DRY=0
FAKE=0
ROOT=""
KEEP_CONF=0
KEEP_STATE=0
KEEP_PACKAGES=0
USERMODE=0
USER_NAME=""

say() { printf '%s\n' "$*"; }
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
act() { if ((DRY)); then say "  would: $*"; else "$@"; fi; }
sys() { if ((DRY || FAKE)); then say "  would: $*"; else "$@"; fi; }

main() {
    while (($#)); do
        case "$1" in
            --keep-conf) KEEP_CONF=1; shift ;;
            --keep-state) KEEP_STATE=1; shift ;;
            --keep-packages) KEEP_PACKAGES=1; shift ;;
            --dry-run) DRY=1; shift ;;
            --user-mode) USERMODE=1; shift ;;
            --user) USER_NAME="${2:?--user needs a name}"; shift 2 ;;
            --root) FAKE=1; ROOT="$(cd "${2:?--root needs a folder}" && pwd)"; shift 2 ;;
            -h|--help) sed -n '2,14p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
            *) die "unknown argument: $1 (--help)" ;;
        esac
    done
    if ((!FAKE)) && [[ "$(id -u)" != 0 ]]; then USERMODE=1; fi # without root only the user mode's install can be removed
    local OPT STATE CONF UNIT UDEV SC
    if ((USERMODE)); then
        ((FAKE)) || [[ "$(id -u)" != 0 ]] || die "the user mode's install is removed by its user, without sudo"
        [[ -n "$USER_NAME" ]] || USER_NAME="$(id -un)"
        local home="$HOME"
        ((FAKE)) && home="$ROOT/home/$USER_NAME"
        OPT="$home/draupne-rover" STATE="$home/draupne-rover/state" CONF="$home/.config/draupne-rover.conf"
        UNIT="$home/.config/systemd/user/$SERVICE.service" UDEV=""
        SC="systemctl --user"
        say "USER MODE: the service of $USER_NAME"
    else
        OPT="$ROOT/opt/draupne-rover" STATE="$ROOT/var/lib/draupne-rover" CONF="$ROOT/etc/draupne-rover.conf"
        UNIT="$ROOT/etc/systemd/system/$SERVICE.service" UDEV="$ROOT/etc/udev/rules.d/$UDEV_NAME"
        SC="systemctl"
    fi
    local MANIFEST="$OPT/install.manifest"
    ((DRY)) && say "DRY RUN: nothing is changed."

    local entries=()
    if [[ -f "$MANIFEST" ]]; then
        mapfile -t entries < "$MANIFEST"
    else
        say "No $MANIFEST: removing only the service and $OPT; nothing else is known to be install.sh's."
    fi
    has() { local e; for e in "${entries[@]}"; do [[ "$e" == "$1" ]] && return 0; done; return 1; }

    say "Removing the service $SERVICE"
    if [[ -f "$UNIT" ]] || ((FAKE)); then
        sys $SC disable --now "$SERVICE" || true
        act rm -f "$UNIT"
        say "  removed $UNIT"
        sys $SC daemon-reload
        sys $SC reset-failed "$SERVICE" 2>/dev/null || true
    else
        say "  no $UNIT"
    fi

    if has "file $UDEV_NAME"; then
        act rm -f "$UDEV"
        say "Removed the ModemManager rule $UDEV"
        sys udevadm control --reload-rules
    fi

    local e user
    for e in "${entries[@]}"; do
        case "$e" in
            "group dialout "*)
                user="${e#group dialout }"
                say "Taking $user out of the group dialout (install.sh had added it)"
                sys gpasswd -d "$user" dialout || true
                ;;
            "linger "*)
                say "Turning linger off for ${e#linger } (install.sh had turned it on)"
                sys loginctl disable-linger "${e#linger }" || true
                ;;
            "package "*)
                if ((KEEP_PACKAGES)); then
                    say "Kept the package ${e#package } (--keep-packages)"
                else
                    say "Removing the package ${e#package } (install.sh had installed it)"
                    sys env DEBIAN_FRONTEND=noninteractive apt-get -y -q remove "${e#package }" || say "  could not remove ${e#package }"
                fi
                ;;
        esac
    done

    if has "file conf"; then
        if ((KEEP_CONF)); then
            say "Kept $CONF (--keep-conf)"
        elif [[ -f "$CONF" ]]; then
            say "Removing $CONF; it was:"
            sed 's/^/    /' "$CONF"
            act rm -f "$CONF"
        fi
    elif [[ -f "$CONF" ]]; then
        say "Kept $CONF: it was there before install.sh"
    fi

    if has "dir state"; then
        if ((KEEP_STATE)); then
            say "Kept $STATE (--keep-state)"
        elif [[ -d "$STATE" ]]; then
            say "Removing $STATE ($(du -sh "$STATE" 2>/dev/null | awk '{print $1}'))"
            act rm -rf "$STATE"
        fi
    elif [[ -d "$STATE" ]]; then
        say "Kept $STATE: it was there before install.sh"
    fi

    if [[ -d "$OPT" ]]; then
        say "Removing $OPT ($(du -sh "$OPT" 2>/dev/null | awk '{print $1}'): releases, the bundled Java runtime if any)"
        if ((USERMODE)) && [[ -d "$STATE" ]]; then # the kept state folder lives in it
            local x
            for x in "$OPT"/* "$OPT"/.[!.]*; do
                [[ -e "$x" || -L "$x" ]] || continue
                [[ "$x" == "$STATE" ]] && continue
                act rm -rf "$x"
            done
        else
            act rm -rf "$OPT"
        fi
    fi
    say "Done."
}

main "$@"
