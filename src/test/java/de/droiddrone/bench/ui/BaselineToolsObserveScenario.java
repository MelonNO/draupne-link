package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.bench.hw.StandInSpectator;
import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.fleet.VirtualPilotPc;
import de.droiddrone.pc.gui.BaselineToolsAccess;
import de.droiddrone.pc.video.StanagLabRead;
import de.droiddrone.testing.Ports;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Window;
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

import static de.droiddrone.bench.ui.BaselineToolsKit.*;

/**
 * 2026-11-30 baseline (AREA C, the tools): watching proven still to work after main's 1.0.73 was merged with the fleet
 * work - OBSERVATION's picker and tiles, the spectator and its mirror of a virtual pilot PC, ALLOW SPECTATORS, and the
 * STANAG 4609 settings and streams - all on loopback. OBSERVATION: CHOOSE DRONES ticks two of three (kept), OBSERVE
 * gives two tiles with their names and lines, a tile's own MUTE (kept per drone), a click sharpens it, a double-click
 * enlarges it, cones on the map; STOP OBSERVING. SPECTATOR: a virtual pilot PC flies; WATCH it - SPECTATING, its view
 * mirrored, its OBSERVER mode followed; STOP WATCHING. ALLOW SPECTATORS: a stand-in spectator joins this PC's flight
 * (+1 WATCHING) and is sent away when it is switched off. STANAG 4609: the settings refuse what they must, SAVE keeps
 * loopback addresses, STREAMS on sends the idle drone's page to this scene's port as whole transport-stream packets
 * with KLV naming the drone, off stops it.
 */
@Tag("ui")
class BaselineToolsObserveScenario {
    /** The main window's button with this tooltip (the tiles' MUTE all say "Mute"; their tooltips differ). */
    private static List<AbstractButton> byTip(Ui ui, Window w, String tip) {
        List<AbstractButton> out = new ArrayList<>();
        for (AbstractButton b : ui.all(AbstractButton.class)) {
            if (Ui.edt(() -> SwingUtilities.getWindowAncestor(b) == w && tip.equals(b.getToolTipText()))) out.add(b);
        }
        return out;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void chooseContaining(Ui ui, JComboBox combo, String part) {
        String item = Ui.edt(() -> {
            for (int i = 0; i < combo.getItemCount(); i++) if (String.valueOf(combo.getItemAt(i)).contains(part)) return String.valueOf(combo.getItemAt(i));
            return null;
        });
        if (item == null) throw new AssertionError("No entry with \"" + part + "\" in " + "the list");
        ui.choose(combo, item);
    }

    @SuppressWarnings("rawtypes")
    private static JComboBox connectAs(Ui ui, Window main) {
        return comboWith(ui, main, "Observation - watch idle drones");
    }

    private static String pill(Ui ui, Window main, String... starts) {
        for (String t : ui.texts()) for (String s : starts) if (t.startsWith(s)) return t;
        return "";
    }

    /**
     * Two of three idle drones chosen and watched: their tiles, a tile's MUTE, a click and a double-click on one, the
     * cones on the map; STOP OBSERVING.
     */
    @Test
    void observationChoosesWatchesMutesSharpensEnlargesAndStops() throws Exception {
        AppRig.scenario("baseline-tools-observation").drones(3).run(rig -> {
            Ui ui = rig.ui;
            Window main = rig.main();
            ui.choose(connectAs(ui, main), "Observation - watch idle drones");
            rig.check(within(3000, () -> ui.sees("OBSERVER MODE") && has(ui, main, "CHOOSE DRONES")), "CONNECT AS Observation: OBSERVER MODE, CHOOSE DRONES");
            ui.click("CHOOSE DRONES");
            ui.until("the picker", 5000, () -> ui.window("choose the drones") != null);
            Window picker = ui.window("choose the drones");
            rig.check(ui.sees("Up to 6 drones."), "the picker says up to 6 drones");
            List<VirtualDrone> drones = rig.fleet.drones();
            String a = drones.get(0).name(), b = drones.get(1).name(), c = drones.get(2).name();
            for (VirtualDrone d : drones) rig.check(ui.has(d.name() + " VIRTUAL - online"), "the picker lists " + d.name() + " VIRTUAL - online");
            ui.click(a + " VIRTUAL - online");
            ui.click(b + " VIRTUAL - online");
            ui.shot("two of three ticked");
            ui.click(in(ui, picker, "OK"));
            rig.check(within(3000, () -> {
                String set = String.valueOf(settings(rig).get("observe.phones"));
                return set.contains(a) && set.contains(b) && !set.contains(c);
            }), "the two are kept: observe.phones=" + settings(rig).get("observe.phones"));
            rig.check(rig.loggedWithin("Observation: ", 3000), "the log says which were chosen");
            ui.click("OBSERVE");
            rig.check(within(40_000, () -> ui.sees("OBSERVING 2")), "OBSERVE: the header says OBSERVING 2");
            rig.check(within(40_000, () -> ui.texts().stream().filter(t -> t.contains(" FPS")).count() == 2), "each tile has its picture line (size, FPS): "
                    + ui.texts().stream().filter(t -> t.contains("FPS")).toList());
            rig.check(ui.sees("1 " + a) || ui.sees("1 " + b), "the tiles are numbered and named: " + ui.texts().stream().filter(t -> t.matches("\\d \\S+")).toList());
            Ui.pause(1500);
            ui.shot("two drones watched");

            // a tile's own MUTE, kept per drone
            List<AbstractButton> mutes = byTip(ui, main, "Mute this drone (others play on)");
            rig.check(mutes.size() == 2, "each tile has its own MUTE: " + mutes.size());
            if (!mutes.isEmpty()) {
                ui.click(mutes.get(0));
                rig.check(within(2000, () -> byTip(ui, main, "Muted - press to hear this drone").size() == 1), "MUTE pressed: that tile says Muted, the other plays on");
                rig.check(within(3000, () -> settings(rig).entrySet().stream()
                        .anyMatch(e -> e.getKey().startsWith("audio.muted.") && "true".equals(e.getValue()))), "and it is kept for that drone (audio.muted.<drone>)");
                ui.click(byTip(ui, main, "Muted - press to hear this drone").get(0));
                rig.check(within(2000, () -> byTip(ui, main, "Muted - press to hear this drone").isEmpty()), "pressed again: it plays again");
            }

            // a click sharpens a tile; a double-click enlarges it and back
            List<Component> tiles = ui.all(Component.class).stream().filter(t -> t.getClass().getSimpleName().equals("Tile") && Ui.edt(() -> SwingUtilities.getWindowAncestor(t) == main)).toList();
            rig.check(tiles.size() == 2, "two tiles: " + tiles.size());
            if (tiles.size() == 2) {
                Component t0 = tiles.get(0), t1 = tiles.get(1);
                int w0 = Ui.edt(t0::getWidth), h0 = Ui.edt(t0::getHeight);
                ui.clickAt(t0, w0 / 2, h0 / 2);
                String medium = de.droiddrone.pc.VideoNames.of(de.droiddrone.pc.ControlLink.Tier.NORMAL); // round 11: MEDIUM (was SHARP)
                rig.check(within(5000, () -> ui.texts().stream().anyMatch(t -> t.contains("FPS") && t.contains(medium))), "a click on a tile: its line says " + medium);
                ui.shot("a tile chosen: " + medium);
                ui.doubleClickAt(t0, w0 / 2, h0 / 2);
                rig.check(within(3000, () -> !t1.isShowing() && t0.getWidth() > w0 + 50), "a double-click enlarges it; the other tile hides");
                ui.shot("a tile enlarged");
                ui.doubleClickAt(t0, Ui.edt(t0::getWidth) / 2, Ui.edt(t0::getHeight) / 2);
                rig.check(within(3000, t1::isShowing), "a double-click again: both tiles back");
            }
            Component minimap = ui.first(Component.class, m -> m.getClass().getSimpleName().equals("MapView") && SwingUtilities.getWindowAncestor(m) == main);
            rig.check(within(10_000, () -> BaselineToolsAccess.observedOnMap(minimap) == 2), "both tiles' drones are on the map with their cones: "
                    + Ui.edt(() -> BaselineToolsAccess.observedOnMap(minimap)));

            int from = rig.log().size();
            ui.click("STOP OBSERVING");
            rig.check(within(10_000, () -> has(ui, main, "OBSERVE") && !ui.sees("OBSERVING 2")), "STOP OBSERVING: OBSERVE again, the header no longer OBSERVING");
            rig.check(within(5000, () -> !logSince(rig, from, "Observation stopped.").isEmpty()), "the log says: Observation stopped.");
            rig.check(within(5000, () -> BaselineToolsAccess.observedOnMap(minimap) == 0), "the cones are off the map");
            ui.shot("observation stopped");
        });
    }

    /**
     * A virtual pilot PC (loopback, its own drone) flies; this PC CONNECT AS Spectator, WATCH: SPECTATING, the pilot
     * PC's view mirrored; it switches to observing: followed here; STOP WATCHING.
     */
    @Test
    void theSpectatorWatchesAndMirrorsAVirtualPilotPc() throws Exception {
        VirtualPilotPc[] pc = new VirtualPilotPc[1];
        try {
            AppRig.scenario("baseline-tools-spectator").drones(1).run(rig -> {
                Ui ui = rig.ui;
                Window main = rig.main();
                pc[0] = new VirtualPilotPc(rig.fleet, rig.config, "PCZulu", rig.fleetLog::add);
                pc[0].fly(Fleet.DEFAULT_LAT + 0.0008, Fleet.DEFAULT_LON + 0.0012);
                rig.film.remark("The virtual pilot PC: " + pc[0].address() + ":" + pc[0].port() + " flies " + pc[0].drone().name());
                ui.choose(connectAs(ui, main), "Spectator - watch only");
                rig.check(within(3000, () -> ui.sees("SPECTATOR MODE") && ui.sees("PILOT PC")), "CONNECT AS Spectator: SPECTATOR MODE, the list is PILOT PC");
                @SuppressWarnings("rawtypes")
                JComboBox pcs = ui.first(JComboBox.class, cb -> SwingUtilities.getWindowAncestor(cb) == main && cb.getItemCount() > 0
                        && String.valueOf(cb.getItemAt(0)).contains("PC"));
                rig.check(within(20_000, () -> {
                    for (int i = 0; i < pcs.getItemCount(); i++) if (String.valueOf(pcs.getItemAt(i)).contains("PCZulu")) return true;
                    return false;
                }), "the virtual pilot PC is in the list");
                chooseContaining(ui, pcs, "PCZulu");
                ui.click("WATCH");
                rig.check(within(40_000, () -> ui.sees("SPECTATING")), "WATCH: SPECTATING");
                rig.check(rig.loggedWithin("SPECTATOR: watching the pilot PC", 20_000), "the log: SPECTATOR: watching the pilot PC ...");
                rig.check(rig.loggedWithin("Spectator: the pilot PC's view mirrored here.", 20_000), "its view is mirrored here");
                // the LINK card names the pilot PC watched ("WATCHING PCZulu (VIRTUAL)"), the OSD says SPECTATOR (fin-ui: the scene
                // looked for the drone's name there)
                rig.check(within(10_000, () -> ui.texts().stream().anyMatch(t -> t.startsWith("WATCHING PCZulu"))),
                        "the LINK card says WATCHING PCZulu: " + ui.texts().stream().filter(t -> t.startsWith("WATCHING")).toList());
                rig.check(rig.loggedWithin("fly " + pc[0].drone().name() + ",", 10_000),
                        "the log names the drone the pilot PC flies: SPECTATOR: watching the pilot PC (...) fly " + pc[0].drone().name());
                Ui.pause(2000);
                ui.shot("watching the virtual pilot PC");
                pc[0].observe(List.of(rig.drone(0)));
                rig.check(rig.loggedWithin("OBSERVER mode", 30_000), "the pilot PC switched to observing: followed here (OBSERVER mode)");
                Ui.pause(3000);
                ui.shot("the pilot PC observing, mirrored");
                ui.click("STOP WATCHING");
                rig.check(within(10_000, () -> has(ui, main, "WATCH") && !ui.sees("SPECTATING")), "STOP WATCHING: WATCH again, no longer SPECTATING");
                ui.shot("watching stopped");
            });
        } finally {
            if (pc[0] != null) pc[0].close();
        }
    }

    /** ALLOW SPECTATORS on: a stand-in spectator joins this PC's flight, +1 WATCHING; switched off: it is sent away. */
    @Test
    void allowSpectatorsLetsOneWatchAndOffSendsItAway() throws Exception {
        AppRig.scenario("baseline-tools-allow-spectators").drones(1).setting("allowSpectators", "true").run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            pilot.connect();
            pilot.waitForVideo();
            try (StandInSpectator s = new StandInSpectator(InetAddress.getLoopbackAddress(), rig.config.getPort(), rig.config.getKey())) {
                boolean joined = s.join(15_000);
                rig.check(joined, "the stand-in spectator is let in: " + s.words());
                rig.check(within(10_000, () -> ui.texts().stream().anyMatch(t -> t.contains("+1 WATCHING"))), "the header says +1 WATCHING: " + pill(ui, rig.main(), "LINK"));
                rig.check(rig.loggedWithin("Spectator watching from 127.0.0.1", 5000), "the log: Spectator watching from 127.0.0.1");
                Ui.pause(1500);
                rig.check(s.streamPackets() > 0, "the spectator gets the picture: " + s.streamPackets() + " packets");
                ui.shot("+1 WATCHING");
                int from = rig.log().size();
                ui.click(LabSceneKit.openRow(rig, "LINK", "ALLOW SPECTATORS"));
                LabSceneKit.closeMenus(ui);
                rig.check(within(5000, () -> !logSince(rig, from, "Spectators sent away (Allow spectators is off).").isEmpty()), "switched off: the spectator is sent away");
                rig.check(within(5000, () -> ui.texts().stream().noneMatch(t -> t.contains("WATCHING") && t.contains("+"))), "the header no longer counts one watching");
                ui.shot("ALLOW SPECTATORS off");
            }
            pilot.standby();
        });
    }

    /** The datagrams a loopback port gets: counted, checked for whole 188-byte packets, kept while asked. */
    private static final class Catch implements AutoCloseable {
        final DatagramSocket socket;
        final ByteArrayOutputStream kept = new ByteArrayOutputStream();
        volatile boolean on = true, keeping;
        volatile int datagrams, notWhole;
        volatile long lastAt;

        Catch() throws java.io.IOException {
            socket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
            socket.setSoTimeout(200);
            Thread t = new Thread(() -> {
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
                    if (keeping) synchronized (kept) {
                        kept.write(p.getData(), 0, p.getLength());
                    }
                }
            }, "baselineStanagCatch");
            t.setDaemon(true);
            t.start();
        }

        @Override
        public void close() {
            on = false;
            socket.close();
        }
    }

    private static int sendToPort() {
        for (int i = 0; i < 50; i++) {
            int p = Ports.free();
            if (p <= 65_000) return p;
        }
        throw new IllegalStateException("no free port under 65000");
    }

    private static JTextField fieldIn(Ui ui, Window w, java.util.function.Predicate<JTextField> which) {
        for (JTextField f : ui.all(JTextField.class)) if (Ui.edt(() -> SwingUtilities.getWindowAncestor(f) == w && which.test(f))) return f;
        return null;
    }

    /**
     * STANAG 4609 SETTINGS: a two-letter country and a SEND TO that is no address refused, each said; loopback addresses
     * saved and kept; STREAMS on: the idle drone's page arrives on this scene's port - whole TS packets, H.264, KLV
     * naming the drone and the mission; the settings' row says what it shows; STREAMS off: nothing more arrives.
     */
    @Test
    void stanagSettingsRefuseSaveAndTheStreamReachesThisPcUntilOff() throws Exception {
        AppRig.scenario("baseline-tools-stanag").drones(1).setting("advanced", "true").run(rig -> {
            Ui ui = rig.ui;
            String name = rig.drone(0).name();
            try (Catch in = new Catch()) {
                String sendTo = "127.0.0.1:" + sendToPort(), own = "127.0.0.1:" + in.socket.getLocalPort();
                ui.click(LabSceneKit.openRow(rig, "LINK", "STANAG 4609 SETTINGS"));
                Window s = waitDialog(ui, "STANAG 4609", 5000);
                rig.check(ui.sees("STANAG 4609 STREAMS") && ui.sees("SEND TO") && ui.sees("MISSION ID") && ui.sees("COUNTRY"), "the settings: SEND TO, MISSION ID, COUNTRY, the camera");
                JTextField target = fieldIn(ui, s, f -> f.getText().trim().matches("[^\\s:/]+:\\d{1,5}") && (f.getToolTipText() == null || !f.getToolTipText().startsWith("host:port for ")));
                JTextField country = fieldIn(ui, s, f -> f.getText().trim().matches("[A-Z]{3}"));
                JTextField drone = fieldIn(ui, s, f -> f.getToolTipText() != null && f.getToolTipText().startsWith("host:port for " + name + "."));
                rig.check(target != null && country != null && drone != null, "SEND TO, COUNTRY and " + name + "'s own row are there");
                if (target == null || country == null || drone == null) return;
                List<JTextField> all = ui.all(JTextField.class).stream().filter(f -> Ui.edt(() -> SwingUtilities.getWindowAncestor(f) == s)).toList();
                JTextField mission = all.get(all.indexOf(target) + 1);

                ui.fill(country, "NO");
                ui.click(in(ui, s, "SAVE"));
                Window bad = waitDialog(ui, "STANAG 4609", 3000);
                rig.check(within(3000, () -> ui.sees("COUNTRY must be three letters, e.g. NOR.")), "a two-letter country is refused: COUNTRY must be three letters");
                ui.shot("COUNTRY refused");
                ui.click("OK");
                ui.fill(country, "NOR");
                ui.fill(target, "nonsense");
                ui.click(in(ui, s, "SAVE"));
                rig.check(within(3000, () -> ui.sees("SEND TO must be host:port")), "SEND TO that is no address is refused");
                ui.click("OK");
                rig.check(s.isShowing(), "refused: the settings stay open");
                ui.fill(target, sendTo);
                ui.fill(mission, "BASELINE");
                ui.fill(drone, own);
                ui.shot("loopback addresses typed");
                int from = rig.log().size();
                ui.click(in(ui, s, "SAVE"));
                ui.until("the settings closed by SAVE", 5000, () -> !s.isShowing());
                rig.check(within(5000, () -> !logSince(rig, from, "STANAG 4609: " + sendTo).isEmpty()), "the log says the address saved");
                java.util.Map<String, String> saved = rig.settingsOnDisk();
                rig.check(sendTo.equals(saved.get("stanag.target")) && own.equals(saved.get("stanag.to." + name)) && "BASELINE".equals(saved.get("stanag.missionId"))
                        && "NOR".equals(saved.get("stanag.country")), "kept: stanag.target, stanag.to." + name + ", stanag.missionId, stanag.country: " + saved.get("stanag.target")
                        + ", " + saved.get("stanag.to." + name) + ", " + saved.get("stanag.missionId") + ", " + saved.get("stanag.country"));

                int onFrom = rig.log().size();
                ui.click(LabSceneKit.openRow(rig, "LINK", "STANAG 4609 STREAMS"));
                LabSceneKit.closeMenus(ui);
                rig.check(within(5000, () -> !logSince(rig, onFrom, "STANAG 4609 streams on").isEmpty()), "STREAMS on: the log says where to: "
                        + logSince(rig, onFrom, "STANAG 4609"));
                boolean came = within(60_000, () -> in.datagrams > 0);
                rig.check(came, "the idle drone's page arrives on this scene's port " + own + " (the encoders' process starts first)");
                if (came) {
                    in.keeping = true;
                    Ui.pause(12_000);
                    in.keeping = false;
                    Path file = rig.sandbox.root().resolve("stanag-" + name + ".ts");
                    synchronized (in.kept) {
                        Files.write(file, in.kept.toByteArray());
                    }
                    rig.check(in.notWhole == 0, "every datagram whole TS packets (188 bytes, 0x47): " + in.notWhole + " not, of " + in.datagrams);
                    StanagLabRead.Stream st = StanagLabRead.read(file);
                    rig.film.remark(String.format(Locale.ROOT, "The stream: %s, H.264 %s, KLV %s, %d pictures (%d decoded), %d KLV packets; designations %s.",
                            st.format(), st.h264(), st.klvStream(), st.pictures(), st.decoded(), st.places().size(),
                            st.places().stream().map(StanagLabRead.Place::designation).distinct().toList()));
                    rig.check(st.h264() && st.pictures() >= 20 && st.decoded() > 0, "H.264 pictures that decode (a page at 5 a second): " + st.pictures());
                    rig.check(st.klvStream() && st.places().size() >= 5, "KLV beside them (about one a second): " + st.places().size());
                    rig.check(st.places().stream().anyMatch(p -> name.equals(p.designation())), "the KLV names the drone " + name);
                }
                ui.click(LabSceneKit.openRow(rig, "LINK", "STANAG 4609 SETTINGS"));
                Window again = waitDialog(ui, "STANAG 4609", 5000);
                rig.check(within(5000, () -> ui.sees("IDLE")), "the settings' row says what the drone's stream shows: IDLE");
                ui.shot("the settings while streaming");
                ui.click(in(ui, again, "CLOSE"));
                int offFrom = rig.log().size();
                ui.click(LabSceneKit.openRow(rig, "LINK", "STANAG 4609 STREAMS"));
                LabSceneKit.closeMenus(ui);
                rig.check(within(5000, () -> !logSince(rig, offFrom, "STANAG 4609 streams off.").isEmpty()), "STREAMS off: said in the log");
                Ui.pause(3000);
                int at = in.datagrams;
                Ui.pause(5000);
                rig.check(in.datagrams == at, "and nothing more arrives: " + (in.datagrams - at) + " datagrams in 5 s");
            }
        });
    }
}
