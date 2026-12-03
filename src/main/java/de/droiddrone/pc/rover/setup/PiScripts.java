package de.droiddrone.pc.rover.setup;

import java.util.ArrayList;
import java.util.List;

/**
 * Rover round 8: the commands the Pi install runs on the Pi, each a line for the login user's shell. Each begins with a
 * comment naming its step ("# draupne-facts"): the shell skips it, the log and the tests read it. No command ever holds
 * the password or the link key: the password goes to sudo -S, the key to its command, on the channel's input only.
 * The install itself is the bundle's own install.sh (--no-start with the settings, then --start), so the app and the
 * script cannot drift.
 */
final class PiScripts {
    private PiScripts() {
    }

    /** The folder on the Pi the files go to (deploy.ps1 uses the same), under the login user's home. */
    static final String UPLOAD = "draupne-rover-upload";
    /** The state folders (install.sh): the system mode's and, under the home, the user mode's. */
    static final String STATE_SYSTEM = "/var/lib/draupne-rover", STATE_USER = "draupne-rover/state";

    /** A word for the shell in single quotes, whatever is in it. */
    static String q(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** What CHECK reads; changes nothing. One "KEY=value" a line, END=1 last. */
    static final String FACTS = String.join("\n",
            "# draupne-facts",
            "export LC_ALL=C",
            "echo \"HOME=$HOME\"",
            "echo \"ME=$(id -un)\"",
            "echo \"OS=$(. /etc/os-release 2>/dev/null; echo \"$PRETTY_NAME\")\"",
            "echo \"ARCH=$(uname -m)\"",
            "echo \"MODEL=$(tr -d '\\000' </proc/device-tree/model 2>/dev/null)\"",
            "echo \"DISK=$(df -Pk / 2>/dev/null | awk 'NR==2 {print $4}')\"",
            "echo \"HOMEDISK=$(df -Pk \"$HOME\" 2>/dev/null | awk 'NR==2 {print $4}')\"",
            "echo \"CLOCK=$(date -u +%s)\"",
            "echo \"TS=$(tailscale ip -4 2>/dev/null | head -n 1)\"",
            "echo \"JAVA=$(command -v java >/dev/null 2>&1 && java -version 2>&1 | head -n 1)\"",
            "echo \"JRES=$(sed -n 's/^VERSION=//p' /opt/draupne-rover/jre/.draupne-jre 2>/dev/null)\"",
            "echo \"JREU=$(sed -n 's/^VERSION=//p' \"$HOME/draupne-rover/jre/.draupne-jre\" 2>/dev/null)\"",
            "echo \"FFMPEG=$(command -v ffmpeg)\"",
            "echo \"SUDO=$(sudo -n true 2>/dev/null && echo nopass || echo ask)\"",
            "echo \"ROVERS=$(test -f /etc/systemd/system/draupne-rover.service && { readlink /opt/draupne-rover/current || echo unknown; })\"",
            "echo \"ROVERU=$(test -f \"$HOME/.config/systemd/user/draupne-rover.service\" && { readlink \"$HOME/draupne-rover/current\" || echo unknown; })\"",
            "echo \"NAMES=$(sed -n 's/^NAME=//p' /etc/draupne-rover.conf 2>/dev/null | head -n 1)\"",
            "echo \"NAMEU=$(sed -n 's/^NAME=//p' \"$HOME/.config/draupne-rover.conf\" 2>/dev/null | head -n 1)\"",
            "echo \"NET=$(timeout 6 bash -c 'exec 3<>/dev/tcp/deb.debian.org/80' >/dev/null 2>&1 && echo yes || echo no)\"",
            "echo END=1");

    /** sudo with the password on the input: does it work? Changes nothing (-k: a remembered sudo does not count). */
    static final String SUDO_CHECK = "# draupne-sudo\nsudo -S -k -p '' true";

    /** This PC's public key (on the input) into the login user's authorized_keys, once. */
    static final String PC_KEY = "# draupne-pckey\n"
            + "umask 077; mkdir -p \"$HOME/.ssh\" && touch \"$HOME/.ssh/authorized_keys\" || exit 1; "
            + "k=$(head -n 1 | tr -d '\\r'); [ -n \"$k\" ] || exit 7; "
            + "if grep -qxF \"$k\" \"$HOME/.ssh/authorized_keys\"; then echo KEYTHERE; "
            + "else printf '%s\\n' \"$k\" >> \"$HOME/.ssh/authorized_keys\" && echo KEYADDED; fi";

    /** The SHA-256 of a file already in the upload folder ("" when it is not there). */
    static String have(String file) {
        return "# draupne-have " + file + "\nsha256sum \"$HOME/" + UPLOAD + "/\"" + q(file) + " 2>/dev/null | cut -d' ' -f1";
    }

    /** A file from the input into the upload folder: whole and checked by its SHA-256, or not at all. */
    static String upload(String file, String sha256) {
        String f = "\"$HOME/" + UPLOAD + "/\"" + q(file);
        return "# draupne-upload " + file + "\n"
                + "set -e; mkdir -p \"$HOME/" + UPLOAD + "\"; cat > " + f + ".part; "
                + "s=$(sha256sum " + f + ".part | cut -d' ' -f1); "
                + "if [ \"$s\" = " + q(sha256) + " ]; then mv -f " + f + ".part " + f + "; echo UPLOADED; "
                + "else rm -f " + f + ".part; echo \"DAMAGED $s\"; exit 6; fi";
    }

    /** The bundle's own install.sh taken out of it, beside it in the upload folder. */
    static String script(String bundle, String top) {
        String d = "\"$HOME/" + UPLOAD + "\"";
        return "# draupne-script\nset -e; tar -xzf " + d + "/" + q(bundle) + " -C " + d + " --strip-components=1 " + q(top + "/install.sh")
                + "; chmod +x " + d + "/install.sh; echo SCRIPT";
    }

    /** How a command runs as root: sudo -S (the password on the input), sudo -n (none needed), or not at all (user mode). */
    enum Root { SUDO_PASSWORD, SUDO_NOPASS, USER_MODE }

    /**
     * Phase 1: install.sh --no-start with the settings - everything installed, nothing started. As root, the command's
     * own input is closed at once (exec </dev/null): whatever sudo left on the channel never reaches it.
     * @param home the login user's home on the Pi (sudo's root would read ~ as its own)
     */
    static String install(Root root, String home, String user, String bundle, String jre, PiSettings s) {
        List<String> a = new ArrayList<>();
        a.add("bash");
        a.add(q(home + "/" + UPLOAD + "/install.sh"));
        if (root == Root.USER_MODE) a.add("--user-mode");
        else {
            a.add("--user");
            a.add(q(user));
        }
        a.add("--bundle");
        a.add(q(home + "/" + UPLOAD + "/" + bundle));
        if (jre != null) {
            a.add("--jre");
            a.add(q(home + "/" + UPLOAD + "/" + jre));
        }
        a.add("--no-start");
        a.add("--name");
        a.add(q(s.name()));
        a.add("--port");
        a.add(q(s.port()));
        a.add("--camera");
        a.add(q(s.cameraUrl()));
        a.add("--fc");
        a.add(q(s.fc()));
        return "# draupne-install\n" + asRoot(root, String.join(" ", a));
    }

    /** Phase 3: install.sh --start - refused by the script itself while the key is missing. */
    static String start(Root root, String home) {
        String cmd = "bash " + q(home + "/" + UPLOAD + "/install.sh") + (root == Root.USER_MODE ? " --user-mode" : "") + " --start";
        return "# draupne-start\n" + asRoot(root, cmd);
    }

    private static String asRoot(Root root, String cmd) {
        String inner = "exec </dev/null; " + cmd;
        return switch (root) {
            case SUDO_PASSWORD -> "sudo -S -k -p '' -- bash -c " + q(inner);
            case SUDO_NOPASS -> "sudo -n -- bash -c " + q(inner);
            case USER_MODE -> inner;
        };
    }

    /**
     * Phase 2: the link key (one line "key=..." on the input) into rover.properties, as the login user (it owns the
     * state folder in both modes) - as tools/rover/pi-linkkey.ps1 does, without its restart.
     */
    static String linkKey(boolean userMode) {
        String st = userMode ? "\"$HOME/" + STATE_USER + "\"" : q(STATE_SYSTEM);
        return "# draupne-linkkey\n"
                + "set -e; umask 077; ST=" + st + "; f=\"$ST/rover.properties\"; test -d \"$ST\" || { echo NOSTATE; exit 5; }; "
                + "t=$(mktemp \"$ST/.rover.properties.XXXXXX\"); "
                + "{ grep -v -E '^[[:space:]]*key[[:space:]]*[=:]' \"$f\" 2>/dev/null || true; head -n 1 | tr -d '\\r'; } > \"$t\"; "
                + "chmod 600 \"$t\"; mv -f \"$t\" \"$f\"; echo KEYSET";
    }

    /** The upload folder removed after a good install (kept after a failure: INSTALL again uses it). */
    static final String TIDY = "# draupne-tidy\nrm -rf \"$HOME/" + UPLOAD + "\"";

    /** The step a command is ("facts", "upload ...") from its first line. */
    static String step(String command) {
        String first = command.lines().findFirst().orElse("");
        return first.startsWith("# draupne-") ? first.substring("# draupne-".length()) : "";
    }
}
