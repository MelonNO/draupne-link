package de.droiddrone.pc.rover.setup;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rover round 8: what CHECK read on the Pi (one command, {@link PiScripts#FACTS}; changes nothing): its system, machine,
 * model, disk, clock, Tailscale address, Java, ffmpeg, whether sudo needs a password, whether apt's servers answer, and
 * a rover program already there (system or user mode) with its build and name.
 */
public record PiFacts(String home, String me, String os, String arch, String model, long diskFreeKb, long homeFreeKb,
                      long clockS, String tailscale, String java, String bundledJreSystem, String bundledJreUser,
                      boolean ffmpeg, boolean sudoWithoutPassword, String roverSystem, String roverUser,
                      String nameSystem, String nameUser, boolean internet) {
    private static final Pattern JAVA_VERSION = Pattern.compile("version \"(?:1\\.)?(\\d+)");

    static PiFacts parse(PiShell.Answer a) {
        return new PiFacts(a.value("HOME"), a.value("ME"), a.value("OS"), a.value("ARCH"), a.value("MODEL"), num(a.value("DISK")),
                num(a.value("HOMEDISK")), num(a.value("CLOCK")), a.value("TS"), a.value("JAVA"), a.value("JRES"), a.value("JREU"),
                !a.value("FFMPEG").isEmpty(), "nopass".equals(a.value("SUDO")), a.value("ROVERS"), a.value("ROVERU"),
                a.value("NAMES"), a.value("NAMEU"), "yes".equals(a.value("NET")));
    }

    private static long num(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** The whole answer came (the command's last line). */
    static boolean complete(PiShell.Answer a) {
        return "1".equals(a.value("END"));
    }

    /** The system Java's major version (21 for "openjdk version \"21.0.5\""), 0 for none. */
    public int javaMajor() {
        Matcher m = JAVA_VERSION.matcher(java);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    public boolean arm64() {
        return "aarch64".equals(arch) || "arm64".equals(arch);
    }

    /** A rover program is there in this mode (its service file), its release ("releases/<build>", or "unknown"). */
    public String rover(boolean userMode) {
        return userMode ? roverUser : roverSystem;
    }

    /** Java 21 for the rover program in this mode: the system's, or the bundled one already unpacked. */
    public boolean java21(boolean userMode) {
        return javaMajor() >= 21 || !(userMode ? bundledJreUser : bundledJreSystem).isEmpty();
    }

    /** "1.0.73-20261201-101500" of "releases/1.0.73-20261201-101500". */
    static String build(String release) {
        return release.startsWith("releases/") ? release.substring("releases/".length()) : release;
    }

    /** The system in words: "Debian GNU/Linux 12 (bookworm), 64-bit ARM, Raspberry Pi 5 Model B Rev 1.0". */
    public String system() {
        String machine = arm64() ? "64-bit ARM" : arch.isEmpty() ? "machine unknown" : arch.toLowerCase(Locale.ROOT) + " (not 64-bit ARM)";
        return (os.isEmpty() ? "system unknown" : os) + ", " + machine + (model.isEmpty() ? "" : ", " + model);
    }
}
