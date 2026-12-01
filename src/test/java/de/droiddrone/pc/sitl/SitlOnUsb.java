package de.droiddrone.pc.sitl;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_global_position_int;
import com.MAVLink.common.msg_gps_raw_int;
import com.MAVLink.common.msg_mag_cal_report;
import com.MAVLink.common.msg_param_set;
import com.MAVLink.common.msg_statustext;
import com.MAVLink.common.msg_sys_status;
import com.MAVLink.common.msg_system_time;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.setup.ardu.ArduTools;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.testing.Waits;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * A1 / A2 (2026-11-26, SITL flights pressing the buttons): one ArduPilot Copter (SITL, {@link ArduSitl}) as the flight
 * controller on the bench's USB, for Drone setup's ArduPilot branch driven by its own controls in the sealed app
 * (bench/ui/ArduSetupSitlScenario). The app finds boards on USB through ArduUsb; the scene lists a made-up port on the
 * bench's FakeUsb and hands ArduUsb {@link #usbWire} for it: each open is a TCP connection of its own to SITL's SERIAL1
 * (its second MAVLink port, the phone's in the lab) - the same MAVLink a board speaks over USB. Nothing is put between
 * the app and ArduPilot but a {@link Tap} that reads both ways and writes nothing: what ArduPilot answered the app (its
 * COMMAND_ACKs, its accelerometer calibration's asks, its texts) is held against what the app then said.
 * <p>
 * The bench's own word comes from SITL's first port (its console, SERIAL0 - never the app's), through a MavSession of
 * its own ({@link #console}). RESTART BOARD restarts ArduPilot, and a restarted SITL waits for its console before it
 * starts again (its SERIAL1 too): the console is connected again by a thread of its own as soon as the app asks for the
 * restart or the console falls quiet, and a connection that may be the console is never closed before the end (SITL ends
 * with its console's connection). A fresh board: the instance's eeprom is deleted first; an instance whose ports are all
 * free, never the SITL lab's (60 - 69) nor the SITL tests' own (0 - 12, 30).
 */
public final class SitlOnUsb implements AutoCloseable {
    /** Where the board stands (SitlGateTest's place): Drone setup on a bench, no terrain. */
    public static final double LAT = 59.9, LON = 10.7, ALT = 100;
    /** The instances tried, in this order. */
    static final int[][] INSTANCES = {{40, 59}, {70, 99}};
    /** How long the console may be quiet before it counts as gone: it carries SYSTEM_TIME four times a second. */
    static final long QUIET_MS = 2000;
    static final double PULSE_HZ = 4;
    /** A console connection that has heard nothing this long was queued at an ArduPilot that never took it (ms). */
    static final long UNHEARD_MS = 15_000;

    private final ArduSitl sitl;
    private final Tap tap = new Tap();
    private final List<Consumer<MAVLinkPacket>> listeners = new CopyOnWriteArrayList<>();
    private final List<String> texts = new CopyOnWriteArrayList<>();
    /** The streams the scene asked of the console (message id -> per second): asked again of a restarted ArduPilot. */
    private final Map<Integer, Double> streams = new ConcurrentHashMap<>();
    private final AtomicInteger usbOpens = new AtomicInteger(), usbOpenNow = new AtomicInteger();
    private volatile MavSession console;
    private volatile long lastPacketMs, adoptedMs, restartAskedMs;
    /** When the console last carried the board's own heartbeat (MonoClock). */
    private volatile long beatAt;
    /** 2026-11-30, item 4: ArduPilot's arm state changes on the console, in the order they came ({@link #armEventsSince}). */
    private final List<ArmEvent> armEvents = new CopyOnWriteArrayList<>();
    /** The armed flag of the last heartbeat on the console, null before the first. */
    private volatile Boolean beatArmed;
    private volatile int restarts;
    private volatile boolean on = true;
    private Thread keeper;

    private SitlOnUsb(ArduSitl sitl) {
        this.sitl = sitl;
    }

    /** The folders a board writes outside the run: SITL's own (each instance's eeprom and logs). */
    public static Path[] writes() {
        return new Path[]{ArduSitl.home()};
    }

    /** A fresh board on a free instance, its console up and its pulse asked for. */
    public static SitlOnUsb start() throws Exception {
        Path home = ArduSitl.home();
        if (home == null) throw new IOException("ArduPilot SITL is not installed (" + ArduSitl.ENV + ")");
        int n = freeInstance();
        Files.deleteIfExists(home.resolve("run" + n).resolve("eeprom.bin")); // a board as it comes: nothing set up before
        SitlOnUsb b = new SitlOnUsb(ArduSitl.start(n, LAT, LON, ALT, 1));
        try {
            b.adopt(b.sitl.fc);
            b.stream(msg_system_time.MAVLINK_MSG_ID_SYSTEM_TIME, PULSE_HZ);
            b.keeper = new Thread(b::keep, "sitlOnUsbConsole");
            b.keeper.setDaemon(true);
            b.keeper.start();
        } catch (Exception | Error e) {
            b.close();
            throw e;
        }
        return b;
    }

    static int freeInstance() {
        for (int[] r : INSTANCES) {
            for (int n = r[0]; n <= r[1]; n++) if (SitlLab.portsFree(n)) return n;
        }
        throw new IllegalStateException("no SITL instance with all its ports free in 40 - 59 or 70 - 99");
    }

    public int instance() {
        return sitl.instance;
    }

    /** SITL's SERIAL1: the app's USB. */
    public int usbPort() {
        return sitl.secondPort();
    }

    /** SITL's SERIAL0: the bench's console. */
    public int consolePort() {
        return sitl.secondPort() - 2;
    }

    /** SITL's own log (its output since the start, and its restarts'). */
    public Path log() {
        return ArduSitl.home().resolve("run" + sitl.instance).resolve("sitl.log");
    }

    public boolean alive() {
        return sitl.alive();
    }

    public Tap tap() {
        return tap;
    }

    // ------------------------------------------------------------------ the app's USB

    /** USB opens so far (each a TCP connection of its own), and how many are open now. */
    public int usbOpens() {
        return usbOpens.get();
    }

    public int usbOpenNow() {
        return usbOpenNow.get();
    }

    /**
     * What ArduUsb opens the board's port as: a new connection to SITL's SERIAL1, tapped. A board that can't be reached
     * (restarting) is a port that says nothing: the app hears no heartbeat, as from a board not there.
     */
    public MavSession.Wire usbWire() {
        usbOpens.incrementAndGet();
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), usbPort()), 1000);
            s.setTcpNoDelay(true);
            return new UsbWire(ArduSitl.wire(s));
        } catch (IOException e) {
            try {
                s.close();
            } catch (IOException ignored) {
                // never opened
            }
            return nothing();
        }
    }

    /** A port with nothing on it: no byte ever, gone at once. */
    public static MavSession.Wire nothing() {
        return new MavSession.Wire() {
            @Override
            public void write(byte[] data) throws IOException {
                throw new IOException("nothing on this port");
            }

            @Override
            public int read(byte[] buf, int timeoutMs) {
                return -1;
            }

            @Override
            public void close() {
            }
        };
    }

    private final class UsbWire implements MavSession.Wire {
        private final MavSession.Wire raw;
        private final Parser in = new Parser(), out = new Parser();
        private volatile boolean closed;

        UsbWire(MavSession.Wire raw) {
            this.raw = raw;
            usbOpenNow.incrementAndGet();
        }

        @Override
        public void write(byte[] data) throws IOException {
            tap.feed(out, data, data.length, false);
            raw.write(data);
        }

        @Override
        public int read(byte[] buf, int timeoutMs) throws IOException {
            int n = raw.read(buf, timeoutMs);
            if (n > 0) tap.feed(in, buf, n, true);
            return n;
        }

        @Override
        public void close() {
            synchronized (this) {
                if (!closed) {
                    closed = true;
                    usbOpenNow.decrementAndGet();
                }
            }
            raw.close();
        }
    }

    /**
     * The bytes between the app and ArduPilot, read as MAVLink (both ways, nothing written): ArduPilot's COMMAND_ACKs,
     * the COMMAND_LONGs either sent (the app's commands, ArduPilot's accelerometer asks), ArduPilot's texts and compass
     * reports on that link, and the app's PARAM_SETs.
     */
    public final class Tap {
        /** One frame: when (MonoClock), which way, its message, and the fields the scenes ask of it. */
        public record Frame(long atMs, boolean fromBoard, int msgId, int command, float p1, float p5, int result, String text) {
            public boolean ack(int cmd) {
                return fromBoard && msgId == msg_command_ack.MAVLINK_MSG_ID_COMMAND_ACK && command == cmd;
            }

            public boolean sent(int cmd) {
                return !fromBoard && msgId == msg_command_long.MAVLINK_MSG_ID_COMMAND_LONG && command == cmd;
            }

            /** ArduPilot's COMMAND_LONG to the app (its accelerometer calibration's asks and end). */
            public boolean asked(int cmd) {
                return fromBoard && msgId == msg_command_long.MAVLINK_MSG_ID_COMMAND_LONG && command == cmd;
            }

            public boolean isText() {
                return fromBoard && msgId == msg_statustext.MAVLINK_MSG_ID_STATUSTEXT;
            }

            public boolean compassReport() {
                return fromBoard && msgId == msg_mag_cal_report.MAVLINK_MSG_ID_MAG_CAL_REPORT;
            }

            /** The app's PARAM_SET (text: the parameter's name, p1: its value). */
            public boolean paramSet() {
                return !fromBoard && msgId == msg_param_set.MAVLINK_MSG_ID_PARAM_SET;
            }
        }

        private final List<Frame> frames = new CopyOnWriteArrayList<>();

        void feed(Parser parser, byte[] buf, int n, boolean fromBoard) {
            for (int i = 0; i < n; i++) {
                MAVLinkPacket p = parser.mavlink_parse_char(buf[i] & 0xff);
                if (p != null) take(MavSession.pad(p), fromBoard);
            }
        }

        private void take(MAVLinkPacket p, boolean fromBoard) {
            long now = MonoClock.ms();
            try {
                if (fromBoard && p.msgid == msg_command_ack.MAVLINK_MSG_ID_COMMAND_ACK) {
                    msg_command_ack a = new msg_command_ack(p);
                    frames.add(new Frame(now, true, p.msgid, a.command, 0, 0, a.result, null));
                } else if (p.msgid == msg_command_long.MAVLINK_MSG_ID_COMMAND_LONG) {
                    msg_command_long c = new msg_command_long(p);
                    frames.add(new Frame(now, fromBoard, p.msgid, c.command, c.param1, c.param5, -1, null));
                    // the app asks for a restart: the console is looked for again at once (a restarted SITL waits for it)
                    if (!fromBoard && c.command == ArduTools.MAV_CMD_PREFLIGHT_REBOOT) restartAskedMs = now;
                } else if (fromBoard && p.msgid == msg_statustext.MAVLINK_MSG_ID_STATUSTEXT) {
                    String t = new msg_statustext(p).getText();
                    frames.add(new Frame(now, true, p.msgid, -1, 0, 0, -1, t == null ? "" : t.trim()));
                } else if (fromBoard && p.msgid == msg_mag_cal_report.MAVLINK_MSG_ID_MAG_CAL_REPORT) {
                    msg_mag_cal_report r = new msg_mag_cal_report(p);
                    frames.add(new Frame(now, true, p.msgid, -1, r.compass_id, 0, r.cal_status, null));
                } else if (!fromBoard && p.msgid == msg_param_set.MAVLINK_MSG_ID_PARAM_SET) {
                    msg_param_set s = new msg_param_set(p);
                    frames.add(new Frame(now, false, p.msgid, -1, s.param_value, 0, -1, s.getParam_Id()));
                }
            } catch (RuntimeException ignored) {
                // a frame the library can't read: not one the scenes ask about
            }
        }

        /** The frames from this moment (MonoClock) on, oldest first. */
        public List<Frame> since(long atMs) {
            List<Frame> out = new ArrayList<>();
            for (Frame f : frames) if (f.atMs() >= atMs) out.add(f);
            return out;
        }

        /** ArduPilot's texts on the app's USB from this moment on. */
        public List<String> textsSince(long atMs) {
            List<String> out = new ArrayList<>();
            for (Frame f : since(atMs)) if (f.isText()) out.add(f.text());
            return out;
        }

        /**
         * ArduPilot's answer (COMMAND_ACK result) to the first command of this number the app sent from this moment on
         * (with this param5 when given), or null: none sent, or no answer yet.
         */
        public Integer answer(long fromMs, int command, Float p5) {
            List<Frame> fs = since(fromMs);
            for (int i = 0; i < fs.size(); i++) {
                Frame f = fs.get(i);
                if (!f.sent(command) || p5 != null && Math.round(f.p5()) != Math.round(p5)) continue;
                for (int j = i + 1; j < fs.size(); j++) if (fs.get(j).ack(command)) return fs.get(j).result();
                return null;
            }
            return null;
        }
    }

    // ------------------------------------------------------------------ the bench's console (SERIAL0)

    /** The bench's own session to ArduPilot now (a new one after each restart). */
    public MavSession console() {
        return console;
    }

    /** ArduPilot's own armed flag (its last heartbeat on the console). */
    public boolean armed() {
        MavSession c = console;
        return c != null && c.armedFlag();
    }

    /**
     * 2026-11-30, item 4 (ardu-setup-calibrate: "ARM TEST ... never armed"): one change of ArduPilot's arm state on the
     * console - its heartbeat's flag changed ("heartbeat"), or its own "Arming motors" / "Disarming motors" ("text").
     * {@link #armed()} is the last heartbeat, once a second: ARM TEST armed ArduPilot for 0.4 s and no heartbeat saw it.
     * Its texts come at once, in the console's order with the heartbeats, so a short arm is seen.
     */
    public record ArmEvent(long atMs, boolean armed, String how) {
    }

    /** The arm state changes on the console from this moment (MonoClock) on, oldest first. */
    public List<ArmEvent> armEventsSince(long atMs) {
        List<ArmEvent> out = new ArrayList<>();
        for (ArmEvent e : armEvents) if (e.atMs() >= atMs) out.add(e);
        return out;
    }

    /**
     * 2026-11-30, item 4: from these changes in their order, {armed at all, disarmed after an arm} - whichever word said
     * it first (a heartbeat or a text).
     */
    public static boolean[] armedThenDisarmed(List<ArmEvent> events) {
        boolean armed = false, disarmed = false;
        for (ArmEvent e : events) {
            if (e.armed()) armed = true;
            else if (armed) disarmed = true;
        }
        return new boolean[]{armed, disarmed};
    }

    /** 2026-11-30, item 4: ArduPilot's own word on arming in a text: TRUE "Arming motors", FALSE "Disarming motors", else null. */
    static Boolean armText(String text) {
        if (text == null) return null;
        String t = text.trim();
        if (t.startsWith("Arming motors")) return Boolean.TRUE;
        if (t.startsWith("Disarming motors")) return Boolean.FALSE;
        return null;
    }

    /** Height over its home (m, GLOBAL_POSITION_INT on the console), NaN before the first. */
    public double heightM() {
        MavSession c = console;
        double[] p = c == null ? null : c.position();
        return p == null ? Double.NaN : p[3];
    }

    /** Times ArduPilot was found again on its console after a restart. */
    public int restarts() {
        return restarts;
    }

    /** ArduPilot's texts on the console so far, oldest first. */
    public List<String> texts() {
        return List.copyOf(texts);
    }

    /** Every frame of the console (the current one's: a restart keeps the listener). */
    public void onPacket(Consumer<MAVLinkPacket> l) {
        listeners.add(l);
    }

    public void removePacketListener(Consumer<MAVLinkPacket> l) {
        listeners.remove(l);
    }

    /** A message asked of ArduPilot on the console this many times a second (asked again after a restart); its result. */
    public int stream(int msgId, double hz) throws IOException, InterruptedException {
        streams.put(msgId, hz);
        MavSession c = console;
        if (c == null) throw new IOException("no console");
        return c.stream(msgId, hz);
    }

    /** Every parameter as ArduPilot holds it now, read on the console. */
    public Map<String, Float> params() throws IOException, InterruptedException {
        MavSession c = console;
        if (c == null) throw new IOException("no console");
        return c.readAllParams(60_000);
    }

    /** ArduPilot would arm a position mode: a 3D fix and its position known (its EKF settled). */
    public void awaitReady(long timeoutMs) throws IOException, InterruptedException {
        stream(msg_gps_raw_int.MAVLINK_MSG_ID_GPS_RAW_INT, 5);
        stream(msg_global_position_int.MAVLINK_MSG_ID_GLOBAL_POSITION_INT, 10);
        boolean ready = Waits.until(() -> {
            MavSession c = console;
            double[] p = c == null ? null : c.position();
            return c != null && c.gpsFix() >= 3 && p != null && Math.abs(p[0]) > 1;
        }, timeoutMs);
        if (!ready) {
            MavSession c = console;
            throw new IOException("SITL not ready in " + timeoutMs / 1000 + " s (fix " + (c == null ? "-" : c.gpsFix()) + "): " + lastTexts(8));
        }
    }

    /** ArduPilot's own pre-arm checks pass (SYS_STATUS); throws with its last texts (its PreArm reasons) when they never do. */
    public void awaitPreArm(long timeoutMs) throws IOException, InterruptedException {
        stream(msg_sys_status.MAVLINK_MSG_ID_SYS_STATUS, 2);
        boolean ok = Waits.until(() -> {
            MavSession c = console;
            return c != null && c.preArmOk();
        }, timeoutMs);
        if (!ok) throw new IOException("ArduPilot's pre-arm checks never passed in " + timeoutMs / 1000 + " s: " + lastTexts(12));
    }

    /** The quick (level) accelerometer calibration on the console, as the SITL lab gives its drones; ArduPilot's result. */
    public int simpleAccelCal() throws IOException, InterruptedException {
        return new ArduTools(console).simpleAccelCal();
    }

    /**
     * 2026-11-26 (A1, after RESTORE): ArduPilot restarted from the bench's console, as RESTART BOARD does from the app's
     * USB - what comes or goes only at a start (a feature's own parameters: ADSB_*, AVD_F_*, MAV4_*, TERRAIN_*) is then as
     * its settings say; its console back and the board ready again (a 3D fix, its position known).
     */
    public void restart(long timeoutMs) throws IOException, InterruptedException {
        MavSession c = console;
        if (c == null) throw new IOException("no console");
        int before = restarts;
        // 2026-11-26 (lab-0530: "ArduPilot refused the restart (COMMAND_ACK -1)" - no answer at all): RESTORE writes
        // MAV_SYSID back last (2 -> 1) and Copter 4.7 takes a new system id at once (the app's backups say "sysid 2"
        // right after SETTINGS, no restart between). The reboot went out a moment later to system 2 - the session's
        // target is the id of the last heartbeat - and ArduPilot, system 1 by then, left it to others. MavSession sends a
        // command once (a parameter three times: those got through). Now each ask waits for a heartbeat of the board's
        // first (the session then aims at the id it has now), and is made again while nothing answers and it is still up
        int ack = -1;
        for (int i = 0; i < 3 && ack < 0 && restarts == before; i++) {
            long from = MonoClock.ms();
            if (!Waits.until(() -> beatAt > from || restarts > before, 3000) || restarts > before) break; // quiet: restarting
            ack = new ArduTools(c).reboot();
        }
        // no answer, but quiet since (the answer lost on the way): restarting all the same - its console comes back
        if (ack != 0 && !(ack < 0 && Waits.until(() -> restarts > before, 10_000))) {
            throw new IOException("ArduPilot refused the restart (COMMAND_ACK " + ack + ", asked as system " + c.fcSysId() + ")");
        }
        restartAskedMs = MonoClock.ms(); // the console looked for again at once (a restarted SITL waits for it)
        if (!Waits.until(() -> restarts > before, timeoutMs)) {
            throw new IOException("ArduPilot's console not back " + timeoutMs / 1000 + " s after the restart: " + lastTexts(6));
        }
        awaitReady(timeoutMs);
    }

    /** ArduPilot's compass calibration cancelled on the console (as Mission Planner would); ArduPilot's result. */
    public int cancelCompassCal() throws IOException, InterruptedException {
        return new ArduTools(console).cancelCompassCal();
    }

    public String lastTexts(int n) {
        List<String> t = texts();
        return t.subList(Math.max(0, t.size() - n), t.size()).toString();
    }

    private void adopt(MavSession s) {
        long now = MonoClock.ms();
        lastPacketMs = now;
        adoptedMs = now;
        console = s;
        s.onPacket(p -> {
            if (console != s) return; // the last frames of a console before a restart
            lastPacketMs = MonoClock.ms();
            if (p.msgid == msg_heartbeat.MAVLINK_MSG_ID_HEARTBEAT) { // the board's own (MavSession has taken its id from it)
                msg_heartbeat h = new msg_heartbeat(p);
                if (de.droiddrone.common.MavlinkSniff.isFlightController(h.type, h.autopilot)) {
                    beatAt = lastPacketMs;
                    // 2026-11-30, item 4: its flag's changes kept beside its texts (MAV_MODE_FLAG_SAFETY_ARMED)
                    boolean a = (h.base_mode & 128) != 0;
                    Boolean was = beatArmed;
                    beatArmed = a;
                    if (was != null && was != a) armEvents.add(new ArmEvent(lastPacketMs, a, "heartbeat"));
                }
            }
            for (Consumer<MAVLinkPacket> l : listeners) {
                try {
                    l.accept(p);
                } catch (RuntimeException ignored) {
                    // a listener's own problem
                }
            }
        });
        s.onText(t -> {
            if (console != s) return;
            texts.add(t);
            // 2026-11-30, item 4: ArduPilot's own word on arming, as it comes - a 0.4 s arm falls between two heartbeats
            Boolean a = armText(t);
            if (a != null) armEvents.add(new ArmEvent(MonoClock.ms(), a, "text"));
        });
    }

    /** The console kept: connected again once the app has asked for a restart, or once it falls quiet. */
    private void keep() {
        while (on) {
            boolean lost = MonoClock.ms() - lastPacketMs > QUIET_MS || restartAskedMs > adoptedMs;
            if (!lost) {
                if (!nap(100)) return;
                continue;
            }
            MavSession fresh;
            try {
                fresh = reconnect();
            } catch (InterruptedException e) {
                return;
            }
            if (fresh == null) {
                if (!nap(250)) return;
                continue;
            }
            adopt(fresh);
            restarts++;
            texts.add("(the bench: ArduPilot's console connected again, restart " + restarts + ")");
            for (Map.Entry<Integer, Double> e : streams.entrySet()) {
                try {
                    fresh.stream(e.getKey(), e.getValue());
                } catch (IOException ignored) {
                    // asked again with the next restart
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    private boolean nap(long ms) {
        try {
            Thread.sleep(ms);
            return on;
        } catch (InterruptedException e) {
            return false;
        }
    }

    /**
     * One try at the console: connected, then either ArduPilot's heartbeat (it is the console now) or the connection
     * reset (it was queued at the ArduPilot before the restart, which closed its port). Never closed while it may be the
     * console: SITL ends when its console's connection closes. Null: no console this time.
     */
    private MavSession reconnect() throws InterruptedException {
        Socket s = new Socket();
        Watched w;
        try {
            s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), consolePort()), 1000);
            s.setTcpNoDelay(true);
            w = new Watched(ArduSitl.wire(s));
        } catch (IOException e) {
            try {
                s.close();
            } catch (IOException ignored) {
                // never opened
            }
            return null;
        }
        MavSession m = new MavSession(w);
        boolean kept = false;
        long since = MonoClock.ms();
        try {
            while (on && !w.gone) {
                if (m.awaitHeartbeat(250)) {
                    kept = true;
                    return m;
                }
                // not a byte (a SITL that takes its console writes to it at once): still queued, never taken - let go
                if (!w.heard && MonoClock.ms() - since > UNHEARD_MS) return null;
            }
            return null;
        } finally {
            if (!kept) m.close();
        }
    }

    /** A wire that says whether the other end has said anything, and when it has gone. */
    private static final class Watched implements MavSession.Wire {
        private final MavSession.Wire raw;
        volatile boolean gone, heard;

        Watched(MavSession.Wire raw) {
            this.raw = raw;
        }

        @Override
        public void write(byte[] data) throws IOException {
            raw.write(data);
        }

        @Override
        public int read(byte[] buf, int timeoutMs) throws IOException {
            try {
                int n = raw.read(buf, timeoutMs);
                if (n < 0) gone = true;
                else if (n > 0) heard = true;
                return n;
            } catch (IOException e) {
                gone = true;
                throw e;
            }
        }

        @Override
        public void close() {
            raw.close();
        }
    }

    /** The console closed last (ArduPilot SITL ends with it), then the program. */
    @Override
    public void close() {
        on = false;
        Thread k = keeper;
        if (k != null) {
            k.interrupt();
            try {
                k.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        MavSession c = console;
        if (c != null && c != sitl.fc) c.close();
        sitl.close();
    }
}
