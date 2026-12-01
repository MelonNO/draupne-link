package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.sitl.LabForBench;
import de.droiddrone.pc.video.StanagLabRead;
import de.droiddrone.testing.Ports;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * L15 (2026-11-26, SITL flights pressing the buttons; T10 of the test plan): the STANAG 4609 stream of a real ArduPilot
 * drone flown by the real phone app (the lab), caught on this PC's loopback and held against ArduPilot's own word.
 * MENU > LINK > STANAG 4609 SETTINGS: SEND TO and the drone's own address typed as loopback addresses (127.0.0.1, ports
 * free on this PC) - never a real network; STANAG 4609 STREAMS on. The stream is whole transport-stream packets, H.264
 * pictures and KLV packets named for the drone, and each KLV packet's sensor within 20 m (flat) and 5 m (height above
 * the sea) of where ArduPilot was at the packet's own time. STREAMS off: nothing more comes. Needs the emulator and
 * SITL; under 6 min once the lab is up. {@code gradlew benchLab --tests "*LabStanagScenario.streamMatchesArduPilot"},
 * BENCH_MODE quiet.
 */
@Tag("lab")
class LabStanagScenario {
    private LabForBench lab;
    private final LabFlying fly = LabFlying.of(() -> lab);

    /** One phone; MENU's advanced rows (STANAG 4609, CAMERA VIEW ON THE MAP) shown. */
    private AppRig.Plan withLab(String name) {
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(LabForBench.writes()).fleetButtonsOnRadio().setting("advanced", "true")
                .before(user -> {
                    LabFleetScenario.realHeights(user.dataDir().resolve("tiles"));
                    lab = LabForBench.start(1, 0, user.root().resolve("lab"));
                });
    }

    /** L15's presses (flight-controls.tsv's ids; the settings window's SAVE by its window). */
    static final List<String> PRESSES = List.of("link.phone", "link.pilot-uav", "radio.prearm", "radio.arm", "tools.stanag-settings @air",
            "StanagDialog\tSave @air", "tools.stanag-streams @air", "tools.camera-view-on-map @air", "radio.gps-rescue");

    /** How far (flat, m) and how high (m) a KLV packet's sensor may be from where ArduPilot was. */
    static final double FLAT_M = 20, HEIGHT_M = 5;

    /** The stream caught on a loopback port: every datagram counted, those of a stretch kept. */
    private static final class Catch implements AutoCloseable {
        final DatagramSocket socket;
        private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
        private volatile boolean keeping, on = true;
        private volatile int datagrams, notWhole;
        private volatile long lastAt;

        Catch() throws java.io.IOException {
            socket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
            socket.setSoTimeout(200);
            Thread t = new Thread(this::run, "labStanagCatch");
            t.setDaemon(true);
            t.start();
        }

        private void run() {
            byte[] buf = new byte[65536];
            while (on) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(p);
                } catch (SocketTimeoutException e) {
                    continue;
                } catch (java.io.IOException e) {
                    return;
                }
                datagrams++;
                lastAt = System.currentTimeMillis();
                boolean whole = p.getLength() % 188 == 0;
                for (int i = 0; whole && i < p.getLength(); i += 188) whole = (p.getData()[i] & 0xff) == 0x47;
                if (!whole) notWhole++;
                if (keeping) {
                    synchronized (kept) {
                        kept.write(p.getData(), 0, p.getLength());
                    }
                }
            }
        }

        int port() {
            return socket.getLocalPort();
        }

        byte[] kept() {
            synchronized (kept) {
                return kept.toByteArray();
            }
        }

        @Override
        public void close() {
            on = false;
            socket.close();
        }
    }

    /** A port free on this PC with room for a port per drone after it (SEND TO: StanagDialog.usable). */
    private static int sendToPort() {
        for (int i = 0; i < 50; i++) {
            int p = Ports.free();
            if (p <= 65_000) return p;
        }
        throw new IllegalStateException("no free port under 65000");
    }

    /**
     * L15, one phone. Flown by hand up to 30 m in POS HOLD. MENU > LINK > STANAG 4609 SETTINGS: SEND TO typed as
     * 127.0.0.1 and a free port, the drone's own address as 127.0.0.1 and the port this scene listens on; SAVE (the log
     * says the address). STANAG 4609 STREAMS on. 12 s caught while ArduPilot's place is read every 100 ms; the catch
     * read back with FFmpeg (TsReader): whole 188-byte packets, H.264 pictures that decode, KLV packets with the drone's
     * name, each packet's sensor within 20 m / 5 m of ArduPilot at its time stamp. CAMERA VIEW ON THE MAP switched and
     * back (the settings file follows). STREAMS off: after 3 s nothing more arrives for 6 s. Home by GPS RESCUE.
     */
    @Test
    void streamMatchesArduPilot() throws Exception {
        try {
            withLab("lab-stanag").run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                LabLinkScenario.atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> LabMoreScenario.fleetRows(ui).size() >= 1);
                String name = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                pilot.until("ArduPilot's position", 120_000, () -> lab.position(0) != null);
                LabFleetScenario.choosePhone(ui, rig, name);
                pilot.connect();
                pilot.waitForVideo();
                int d = fly.armByHand(rig, pilot);
                fly.climb(rig, pilot, d, 30);
                rig.film.remark(name + " in the air: " + LabSceneKit.says(lab, d) + ".");

                try (Catch in = new Catch()) {
                    // STANAG 4609 SETTINGS: loopback only
                    int base = sendToPort();
                    String sendTo = "127.0.0.1:" + base, own = "127.0.0.1:" + in.port();
                    ui.click(LabSceneKit.openRow(rig, "LINK", "STANAG 4609 SETTINGS"));
                    ui.until("the STANAG 4609 settings", 5000, () -> LabSceneKit.dialog(ui, "STANAG 4609") != null);
                    java.awt.Window settings = LabSceneKit.dialog(ui, "STANAG 4609");
                    ui.until(name + "'s line in the settings", 10_000, () -> droneField(ui, settings, name) != null);
                    ui.fill(sendToField(ui, settings), sendTo);
                    ui.fill(droneField(ui, settings, name), own);
                    ui.shot("STANAG 4609 settings: loopback addresses");
                    ui.click(LabFleetScenario.inWindow(ui, settings, "Save"));
                    ui.until("the settings saved and closed", 5000, () -> !settings.isShowing());
                    rig.waitForLog("STANAG 4609: " + sendTo, 5000);
                    Map<String, String> saved = LabSceneKit.settings(rig);
                    rig.film.remark("Saved: stanag.target=" + saved.get("stanag.target") + ", stanag.to." + name + "=" + saved.get("stanag.to." + name));
                    rig.check(sendTo.equals(saved.get("stanag.target")) && own.equals(saved.get("stanag.to." + name)),
                            "the settings file has both loopback addresses: " + saved.get("stanag.target") + ", " + saved.get("stanag.to." + name));

                    // STREAMS on; a stretch caught while ArduPilot's place is read
                    int onFrom = rig.log().size();
                    ui.click(LabSceneKit.openRow(rig, "LINK", "STANAG 4609 STREAMS"));
                    LabSceneKit.closeMenus(ui);
                    pilot.until("STANAG 4609 streams on", 5000, () -> !LabSceneKit.linesSince(rig, onFrom, "STANAG 4609 streams on").isEmpty());
                    rig.film.remark("The log: " + LabSceneKit.linesSince(rig, onFrom, "STANAG 4609"));
                    pilot.until("the stream on " + own + " (its encoders' process started first)", 40_000, () -> in.datagrams > 0);
                    // the KLV's time stamp is the app's MonoClock (the wall clock at its start, run on): read by the same clock
                    List<double[]> ardu = new ArrayList<>();
                    in.keeping = true;
                    long until = MonoClock.ms() + 12_000;
                    while (MonoClock.ms() < until) {
                        double[] q = lab.position(d);
                        if (q != null) ardu.add(new double[]{MonoClock.ms(), q[0], q[1], q[2]});
                        Ui.pause(100);
                    }
                    in.keeping = false;
                    byte[] caught = in.kept();
                    Path file = rig.sandbox.root().resolve("stanag-" + name + ".ts");
                    Files.write(file, caught);
                    rig.film.remark(String.format(Locale.ROOT, "Caught %d datagrams so far (%d not whole 188-byte packets); %d bytes kept in %s.",
                            in.datagrams, in.notWhole, caught.length, file));
                    rig.check(in.notWhole == 0, "every datagram whole transport-stream packets (188 bytes, sync 0x47): " + in.notWhole + " not");

                    StanagLabRead.Stream s = StanagLabRead.read(file);
                    rig.film.remark(String.format(Locale.ROOT, "The stream: %s, H.264 %s, KLV %s, %d pictures (%d decoded), times rise %s, %d KLV packets.",
                            s.format(), s.h264(), s.klvStream(), s.pictures(), s.decoded(), s.timesRise(), s.places().size()));
                    rig.check(s.h264() && s.pictures() > 30 && s.decoded() > 0, "H.264 pictures in the stream, decoding: " + s.pictures() + " ("
                            + s.decoded() + " decoded)");
                    rig.check(s.klvStream() && s.places().size() >= 20, "KLV packets beside them (12 s): " + s.places().size());

                    // each KLV packet against ArduPilot at its own time
                    int placed = 0, matched = 0;
                    double worstFlat = 0, worstHeight = 0;
                    List<String> off = new ArrayList<>(), names = new ArrayList<>();
                    for (StanagLabRead.Place p : s.places()) {
                        if (!names.contains(String.valueOf(p.designation()))) names.add(String.valueOf(p.designation()));
                        if (!p.placed()) continue;
                        placed++;
                        double[] q = nearest(ardu, p.timeMs());
                        if (q == null) continue;
                        matched++;
                        double flat = LabFleetScenario.dist(p.lat(), p.lon(), q[1], q[2]), up = Math.abs(p.altM() - q[3]);
                        worstFlat = Math.max(worstFlat, flat);
                        if (!Double.isNaN(up)) worstHeight = Math.max(worstHeight, up);
                        if ((flat > FLAT_M || Double.isNaN(up) || up > HEIGHT_M) && off.size() < 5) {
                            off.add(String.format(Locale.ROOT, "%.6f, %.6f, %.1f m (ArduPilot %.6f, %.6f, %.1f m)", p.lat(), p.lon(), p.altM(), q[1], q[2], q[3]));
                        }
                    }
                    rig.film.remark(String.format(Locale.ROOT, "KLV against ArduPilot: %d of %d packets placed, %d matched in time; worst %.1f m flat,"
                            + " %.1f m in height. Platforms named: %s.", placed, s.places().size(), matched, worstFlat, worstHeight, names));
                    rig.check(names.size() == 1 && name.equalsIgnoreCase(names.get(0)), "every KLV packet names the drone " + name + ": " + names);
                    rig.check(matched >= 20, "KLV packets with the sensor's place, at a time ArduPilot was read: " + matched);
                    rig.check(off.isEmpty(), String.format(Locale.ROOT, "each KLV place within %.0f m (flat) and %.0f m (height) of ArduPilot's:"
                            + " %s", FLAT_M, HEIGHT_M, off));
                    ui.shot("the stream caught");

                    // CAMERA VIEW ON THE MAP (the camera's view the stream's corners are worked out as): switched and back
                    for (int i = 0; i < 2; i++) {
                        Map<String, String> before = LabSceneKit.settings(rig);
                        ui.click(LabSceneKit.openRow(rig, "VIDEO", "CAMERA VIEW ON THE MAP"));
                        LabSceneKit.closeMenus(ui);
                        long end = System.currentTimeMillis() + 5000;
                        List<String> diff = List.of();
                        while (System.currentTimeMillis() < end && (diff = LabSceneKit.changed(before, LabSceneKit.settings(rig))).isEmpty()) Ui.pause(150);
                        rig.film.remark("CAMERA VIEW ON THE MAP: " + diff);
                        rig.check(!diff.isEmpty(), "CAMERA VIEW ON THE MAP: the settings file follows the switch");
                    }

                    // STREAMS off: nothing more
                    int offFrom = rig.log().size();
                    ui.click(LabSceneKit.openRow(rig, "LINK", "STANAG 4609 STREAMS"));
                    LabSceneKit.closeMenus(ui);
                    pilot.until("STANAG 4609 streams off", 5000, () -> !LabSceneKit.linesSince(rig, offFrom, "STANAG 4609 streams off").isEmpty());
                    rig.check("false".equals(LabSceneKit.settings(rig).get("stanag.enabled")), "the settings file: streams off");
                    Ui.pause(3000); // what was on its way (the streams end on a thread of their own)
                    int atOff = in.datagrams;
                    Ui.pause(6000);
                    int after = in.datagrams - atOff;
                    rig.film.remark("After STREAMS off: " + after + " datagrams in 6 s (" + atOff + " before).");
                    rig.check(after == 0, "STREAMS off: nothing more comes (" + after + " datagrams in 6 s)");
                    ui.shot("STANAG 4609 streams off");
                }

                fly.bringHome(rig, ui, pilot, d, () -> LabSceneKit.says(lab, d));
                List<String> missing = rig.census.missing(PRESSES);
                rig.check(missing.isEmpty(), "every press of the scene made: missing " + missing);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    /** ArduPilot's reading {wall ms, lat, lon, height above the sea} nearest in time to t, within 1 s; null: none. */
    private static double[] nearest(List<double[]> ardu, long t) {
        double[] best = null;
        for (double[] q : ardu) if (best == null || Math.abs(q[0] - t) < Math.abs(best[0] - t)) best = q;
        return best == null || Math.abs(best[0] - t) > 1000 ? null : best;
    }

    /** SEND TO: the settings' first field that holds host:port (the drones' fields say whose they are in their tooltips). */
    private static JTextField sendToField(Ui ui, java.awt.Window settings) {
        for (JTextField f : ui.all(JTextField.class)) {
            boolean is = Ui.edt(() -> SwingUtilities.getWindowAncestor(f) == settings && f.getText().trim().matches("[^\\s:/]+:\\d{1,5}")
                    && (f.getToolTipText() == null || !f.getToolTipText().startsWith("host:port for ")));
            if (is) return f;
        }
        throw new AssertionError("No SEND TO field in the STANAG 4609 settings");
    }

    /** A drone's own address in the settings' list (its field's tooltip names it); null while it isn't listed. */
    private static JTextField droneField(Ui ui, java.awt.Window settings, String name) {
        for (JTextField f : ui.all(JTextField.class)) {
            boolean is = Ui.edt(() -> SwingUtilities.getWindowAncestor(f) == settings && f.getToolTipText() != null
                    && f.getToolTipText().startsWith("host:port for " + name + "."));
            if (is) return f;
        }
        return null;
    }
}
