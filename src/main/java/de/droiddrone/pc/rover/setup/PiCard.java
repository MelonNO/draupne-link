package de.droiddrone.pc.rover.setup;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What the owner enters in Raspberry Pi Imager for a rover's Pi (step 3), and what the router gets (step 2's plan) -
 * the design's addresses: router 192.168.144.1, Pi .26, Pixhawk .14, camera .25. The PC's SSH public key is read
 * from its .ssh folder at run time (never kept anywhere else). Plain Java.
 */
public final class PiCard {
    private PiCard() {
    }

    /** The Pi's login (the design's starting value). */
    public static final String USER = "draupne";
    public static final String ROUTER = "192.168.144.1", PI = "192.168.144.26", PIXHAWK = "192.168.144.14", CAMERA = "192.168.144.25";

    /** "RoverAlpha" -> "roveralpha": a host name the Pi takes (letters, digits, hyphens). */
    public static String hostName(String roverName) {
        String h = roverName == null ? "" : roverName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]", "");
        return h.isEmpty() ? "rover" : h.length() > 30 ? h.substring(0, 30) : h;
    }

    /** Raspberry Pi Imager, one setting a line. */
    public static List<String> imagerLines(String roverName) {
        List<String> l = new ArrayList<>();
        l.add("Device: Raspberry Pi 5");
        l.add("OS: Raspberry Pi OS Lite (64-bit)");
        l.add("Storage: the SD card (32 GB or more)");
        l.add("Edit settings > General:");
        l.add("  Host name: " + hostName(roverName));
        l.add("  User name: " + USER + " (any password; SSH uses the key)");
        l.add("  Wireless LAN: off (the rover's router gives the network)");
        l.add("  Locale: your time zone");
        l.add("Edit settings > Services:");
        l.add("  Enable SSH: public-key only - paste this PC's key (COPY)");
        l.add("Write, then the card into the Pi, the Pi's cable into the router.");
        return l;
    }

    /** The router's settings as step 2 writes them, one a line. */
    public static List<String> routerPlan(String apn) {
        List<String> l = new ArrayList<>();
        l.add("Admin password: yours (one for all rovers), kept on this PC encrypted");
        l.add("LAN: " + ROUTER + "/24");
        l.add("Fixed addresses: Pi " + PI + ", Pixhawk " + PIXHAWK + ", camera " + CAMERA);
        l.add("Mobile data: APN " + (apn == null || apn.isBlank() ? "(the SIM's own)" : apn));
        l.add("A read-only user for the Pi (mobile signal and data used)");
        l.add("Wi-Fi: on until the link check, then off");
        return l;
    }

    /** This PC's SSH public key from its .ssh folder (ed25519 first), one line; null: none. */
    public static String publicKey(Path sshDir) {
        for (String n : new String[]{"id_ed25519.pub", "id_ecdsa.pub", "id_rsa.pub"}) {
            Path f = sshDir.resolve(n);
            try {
                if (Files.isRegularFile(f)) {
                    String k = Files.readString(f, StandardCharsets.US_ASCII).strip();
                    if (k.startsWith("ssh-") || k.startsWith("ecdsa-")) return k;
                }
            } catch (java.io.IOException ignored) {
                // the next one
            }
        }
        return null;
    }
}
