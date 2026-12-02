package de.droiddrone.pc.rover.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The rover's health in one short line for the OSD (builder G's hook: {@code RoverHealth.line(link.getRoverState())}),
 * read from ROVER_STATE's extras - the Pi's, the router's and the video's. Only what is worth a look: what is wrong
 * comes first and in capitals only (the OSD's painter warns on an all-capitals part), the rest is terse. Round 3: an OSD
 * line only; with every warning at once it fits a 1280-wide picture (RoverHealthShotTest: about 800 px at 720p). Empty when the rover sends none of it (an older Pi).
 * <p>Examples: {@code "PI UNDER-VOLTAGE · PI 71°C · mobile -97 dBm LTE · small video 0.9 Mbit/s"},
 * {@code "Pi 48°C · disk 11 GB · mobile -85 dBm LTE 1.2 GB · video 1.5 Mbit/s"}. The mobile network is never named by
 * its generation (the pilot's word is "mobile network"; DocsTest): its radio, LTE or NR, is.
 */
public final class RoverHealth {
    private RoverHealth() {}

    /** Hot enough to say so in capitals (the Pi 5 throttles from 80 °C on its own). */
    public static final int HOT_C = 75;
    /** Little disk left (recordings, logs). */
    public static final long LOW_DISK_MB = 1024;
    /** The camera's picture this old: the line says so. */
    public static final int CAMERA_LATE_MS = 1000;

    public static String line(RoverWire.State s) {
        if (s == null) return "";
        List<String> bad = new ArrayList<>(), ok = new ArrayList<>();
        RoverParkWire.Health h = RoverParkWire.Health.decode(s.extra(RoverParkWire.EXTRA_HEALTH));
        if (h != null) {
            if (h.underVoltageNow()) bad.add("PI UNDER-VOLTAGE");
            else if ((h.throttled() & RoverParkWire.Health.UNDER_VOLTAGE_SINCE) != 0 && h.throttled() != RoverParkWire.Health.THROTTLED_UNKNOWN)
                ok.add("under-voltage earlier");
            if (h.throttledNow()) bad.add("PI THROTTLED");
            if (h.diskFreeMb() < LOW_DISK_MB) bad.add("DISK " + h.diskFreeMb() + " MB");
            else ok.add("disk " + h.diskFreeMb() / 1024 + " GB");
        }
        if (s.piTempC >= HOT_C) bad.add("PI " + s.piTempC + "°C");
        else if (s.piTempC > 0) ok.add(0, "Pi " + s.piTempC + "°C");
        RoverParkWire.Router r = RoverParkWire.Router.decode(s.extra(RoverParkWire.EXTRA_ROUTER));
        if (r != null) {
            if (r.has(RoverParkWire.Router.NO_CREDENTIALS)) {
                ok.add("mobile not read");
            } else if (r.has(RoverParkWire.Router.LOGIN_REFUSED)) {
                bad.add("ROUTER LOGIN REFUSED");
            } else if (!r.has(RoverParkWire.Router.READ_OK)) {
                ok.add("mobile ?");
            } else {
                String sig = r.rsrp() != RoverParkWire.Router.NONE ? r.rsrp() + " dBm" : r.rssi() != RoverParkWire.Router.NONE ? r.rssi() + " dBm" : "?";
                String used = gb(r.txMb() + r.rxMb());
                String t = "mobile " + sig + " " + RoverParkWire.Router.networkName(r.network()) + (used.isEmpty() ? "" : " " + used)
                        + (r.ageS() > 30 ? " (" + r.ageS() + " s old)" : "");
                if (!r.has(RoverParkWire.Router.CONNECTED)) bad.add("MOBILE NETWORK DOWN");
                else ok.add(t);
            }
        }
        RoverParkWire.Video v = RoverParkWire.Video.decode(s.extra(RoverParkWire.EXTRA_VIDEO));
        if (v != null) {
            String rate = String.format(Locale.ROOT, "%.1f Mbit/s", v.kbpsSent() / 1000.0);
            ok.add((v.path() == RoverParkWire.Video.PATH_SMALL ? "small video " : "video ") + rate);
            // a warning is said in capitals only (the OSD's painter colours those): no seconds in it
            if (v.cameraAgeMs() == RoverParkWire.Video.AGE_NONE) bad.add("NO CAMERA");
            else if (v.cameraAgeMs() > CAMERA_LATE_MS) bad.add("CAMERA LATE");
            if (v.observers() > 0) ok.add(v.observers() + " watching");
        }
        List<String> all = new ArrayList<>(bad);
        all.addAll(ok);
        return String.join(" · ", all);
    }

    /** Megabytes as "850 MB" / "1.2 GB"; empty for 0. */
    static String gb(long mb) {
        if (mb <= 0) return "";
        return mb < 1000 ? mb + " MB" : String.format(Locale.ROOT, "%.1f GB", mb / 1000.0);
    }
}
