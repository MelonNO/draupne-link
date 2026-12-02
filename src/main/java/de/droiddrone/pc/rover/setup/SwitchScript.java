package de.droiddrone.pc.rover.setup;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_statustext;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * The rover's switch script (tools/rover/draupne_switches.lua, shipped in the app as a resource) put on the Pixhawk's
 * SD card by MAVLink FTP ({@link MavFtp}): the scripts folder found (APM/scripts on a card, "scripts" in the
 * simulator), any other script that also drives the switch outputs (94 - 96: the pilot's toggle_servos.lua on the
 * first rover) saved on this PC and taken off the card, ours written and read back byte for byte, the scripts
 * restarted (MAV_CMD_SCRIPTING) and its "ready" line awaited. Needs SCR_ENABLE 1 and a restart after it (the plan).
 * Disarmed only. Runs on a worker thread.
 */
public final class SwitchScript {
    public static final String NAME = "draupne_switches.lua";
    /** The script says this when it starts. */
    public static final String READY = "draupne_switches ready";
    public static final String CARD_DIR = "/APM/scripts", SIM_DIR = "scripts";
    public static final int MAV_CMD_SCRIPTING = 42701, SCRIPTING_RESTART = 3;
    /** Another script drives the switch outputs: it sets an output by function and names 94, 95 or 96. */
    private static final Pattern DRIVES_SWITCHES = Pattern.compile("(?s)(?=.*set_output_pwm)(?=.*\\b9[456]\\b).*");

    private SwitchScript() {
    }

    /** The script as shipped, with Unix line ends whatever the checkout made of them. */
    public static byte[] content() {
        try (InputStream in = SwitchScript.class.getResourceAsStream(NAME)) {
            if (in == null) throw new IllegalStateException("no " + NAME + " in the app");
            String s = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            return s.getBytes(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A Lua script that would fight ours for the diff outputs, or still drives the removed gear's (96). */
    public static boolean drivesSwitches(String lua) {
        return lua != null && DRIVES_SWITCHES.matcher(lua).matches();
    }

    /**
     * What installing would do on this board: the folder, the other scripts set aside, whether ours is there already
     * (same bytes), and the plan's lines for CONFIRM.
     */
    public record Plan(String dir, boolean dirExists, List<String> setAside, boolean present, List<String> lines) {
        /** Nothing to do: ours is there, nothing else fights it. */
        public boolean done() {
            return present && setAside.isEmpty();
        }
    }

    public static Plan plan(MavFtp ftp) throws IOException, InterruptedException {
        String dir;
        List<MavFtp.Entry> files = ftp.list(CARD_DIR);
        boolean exists = files != null;
        if (exists) dir = CARD_DIR;
        else if (ftp.list("/APM") != null) dir = CARD_DIR; // the card is there, its scripts folder isn't yet
        else { // no APM folder: the simulator (its own folder), or a board without a card (the ready line won't come)
            dir = SIM_DIR;
            files = ftp.list(SIM_DIR);
            exists = files != null;
        }
        List<String> aside = new ArrayList<>();
        boolean present = false;
        if (files != null) {
            for (MavFtp.Entry e : files) {
                if (e.dir() || !e.name().toLowerCase(java.util.Locale.ROOT).endsWith(".lua")) continue;
                byte[] b = ftp.read(dir + "/" + e.name());
                if (e.name().equals(NAME)) present = b != null && java.util.Arrays.equals(b, content());
                else if (b != null && drivesSwitches(new String(b, StandardCharsets.UTF_8))) aside.add(e.name());
            }
        }
        List<String> lines = new ArrayList<>();
        for (String a : aside) lines.add("SET ASIDE: " + dir + "/" + a + " - also drives the diffs or the old gear (saved on this PC first)");
        lines.add(present ? "KEEP: " + dir + "/" + NAME + " - already there" : "WRITE: " + dir + "/" + NAME + " (" + content().length + " bytes)");
        lines.add("Then the scripts restart; it says \"" + READY + "\".");
        return new Plan(dir, exists, List.copyOf(aside), present, List.copyOf(lines));
    }

    /** What an install did: null failure = done; ready = the script said so. */
    public record Result(String failure, List<Path> saved, boolean ready) {
        public boolean ok() {
            return failure == null;
        }
    }

    /**
     * The plan carried out: the others saved to savedDir and removed, ours written and read back, the scripts restarted.
     * @param readyMs how long to wait for the script's ready line
     */
    public static Result install(MavSession fc, MavFtp ftp, Plan p, Path savedDir, Consumer<String> log, long readyMs)
            throws InterruptedException {
        String refused = RoverSetupWriter.refusal(fc); // armed, or not an ArduRover (review R4: a drone's board on the cable)
        if (refused != null) return new Result(refused, List.of(), false);
        List<Path> saved = new ArrayList<>();
        try {
            for (String a : p.setAside()) {
                byte[] b = ftp.read(p.dir() + "/" + a);
                if (b == null) continue;
                Files.createDirectories(savedDir);
                String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss"));
                Path f = savedDir.resolve(a.replace(".lua", "") + " " + stamp + ".lua");
                Files.write(f, b);
                saved.add(f);
                ftp.remove(p.dir() + "/" + a);
                log.accept("Set aside: " + a + " (saved as " + f.getFileName() + ")");
            }
            if (!p.present()) {
                if (!p.dirExists()) ftp.mkdir(p.dir());
                byte[] mine = content();
                ftp.write(p.dir() + "/" + NAME, mine, null);
                byte[] back = ftp.read(p.dir() + "/" + NAME);
                if (back == null || !java.util.Arrays.equals(back, mine)) return new Result(NAME + " reads back different: written again?", saved, false);
                log.accept("Written and read back: " + p.dir() + "/" + NAME);
            }
        } catch (IOException e) {
            return new Result("FTP: " + e.getMessage(), saved, false);
        }
        boolean ready = restart(fc, log, readyMs);
        return new Result(null, saved, ready);
    }

    /** The scripts restarted and the ready line waited for; false: not seen (scripting off, or a restart needed). */
    static boolean restart(MavSession fc, Consumer<String> log, long readyMs) throws InterruptedException {
        boolean[] seen = {false};
        Object lock = new Object();
        Consumer<MAVLinkPacket> l = pk -> {
            if (pk.msgid != msg_statustext.MAVLINK_MSG_ID_STATUSTEXT) return;
            String t = new msg_statustext(pk).getText();
            if (t == null || !t.trim().startsWith(READY)) return;
            synchronized (lock) {
                seen[0] = true;
                lock.notifyAll();
            }
        };
        fc.onPacket(l);
        try {
            int r;
            try {
                r = fc.command(MAV_CMD_SCRIPTING, SCRIPTING_RESTART, 0, 0, 0, 0, 0, 0, 3000);
            } catch (IOException e) {
                r = -1;
            }
            log.accept(r == 0 ? "Scripts restarted." : "Scripts not restarted (" + r + "): RESTART PIXHAWK starts it.");
            long end = de.droiddrone.pc.MonoClock.ms() + readyMs;
            synchronized (lock) {
                while (!seen[0]) {
                    long left = end - de.droiddrone.pc.MonoClock.ms();
                    if (left <= 0) break;
                    lock.wait(left);
                }
                if (seen[0]) log.accept("The script runs: \"" + READY + "\".");
                return seen[0];
            }
        } finally {
            fc.removePacketListener(l);
        }
    }
}
