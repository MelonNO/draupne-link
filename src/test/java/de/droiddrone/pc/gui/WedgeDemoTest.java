package de.droiddrone.pc.gui;

import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.air.GroupLink;
import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.fleet.WedgeDrones;
import de.droiddrone.pc.map.TileCache;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (Q-99 flyable demo): DEMO's wedge part in the window ({@link WedgeDemo}) with a made-up window - its start
 * picture step by step, its card's line, its side view from the group's picture, a link of the pilot's own never cut,
 * RESTART (the same ones anew) and the end (nothing it put on left). The drones are real (WedgeDrones, loopback); the
 * window's parts are stand-ins. WedgeDemoLoopbackTest flies them with the PC's real link and fleet logic.
 * 2026-11-27 Q-99 demo, shared world: the start picture is all of them on the ground by DEMO's launch point, each
 * marked SAFE TO AUTOLAUNCH - no CONNECT, no FOLLOW GROUP of its own; the keys arm (X).
 */
class WedgeDemoTest {
    @TempDir
    Path dir;

    private final List<String> log = new CopyOnWriteArrayList<>();
    private final List<String> clicks = new CopyOnWriteArrayList<>();
    private final List<List<String>> noted = new CopyOnWriteArrayList<>(), forgotten = new CopyOnWriteArrayList<>();
    /** 2026-11-27 Q-99 demo, shared world: where the window puts the row (null: the map's centre). */
    private volatile double[] place;
    private final Set<String> marked = new HashSet<>(), chosen = new HashSet<>();
    private final JLayeredPane layer = new JLayeredPane();
    private Fleet fleet;
    private MapView map;
    private WedgeDemo demo;
    private volatile boolean namesKnown = true;
    private volatile String flown;
    private volatile GroupLink.Picture picture;
    private JComponent side;
    private boolean ended;

    @AfterEach
    void tearDown() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            if (demo != null) demo.close();
        });
        if (fleet != null) fleet.close();
    }

    private WedgeDemo.Host host() {
        return new WedgeDemo.Host() {
            public Fleet fleet() {
                return fleet;
            }

            public int armIndex() {
                return 4;
            }

            public int modeIndex() {
                return 5;
            }

            public MapView map() {
                return map;
            }

            public double[] place() {
                return place;
            }

            public JLayeredPane cardLayer() {
                return layer;
            }

            public void sideView(JComponent view) {
                side = view;
            }

            public void noteDrones(List<String> names) {
                noted.add(names);
            }

            public void forgetDrones(List<String> names) {
                forgotten.add(names);
                if (names.stream().anyMatch(n -> n.equalsIgnoreCase(flown))) flown = null; // a link to one of them ends
                picture = null;
                marked.clear();
                chosen.clear();
            }

            public void scanNames() {
            }

            public boolean namesKnown(List<String> names) {
                return namesKnown;
            }

            public String flown() {
                return flown;
            }

            public List<JMenuItem> items(String phone) { // the items FleetOps gives, pressed as the pilot does
                List<JMenuItem> out = new ArrayList<>();
                if (picture == null) {
                    JMenuItem add = new JMenuItem((chosen.contains(phone) ? "FOLLOW GROUP: leave out " : "FOLLOW GROUP: add ") + phone);
                    add.addActionListener(e -> {
                        clicks.add(add.getText());
                        if (!chosen.remove(phone)) chosen.add(phone);
                    });
                    out.add(add);
                    if (!chosen.isEmpty()) {
                        JMenuItem start = new JMenuItem("FOLLOW GROUP: start (" + chosen.size() + " follow " + flown + ")");
                        start.addActionListener(e -> {
                            clicks.add("start " + chosen.size());
                            picture = new GroupLink.Picture(60, 10, 0, List.of(), 50, 70, 40, chosen.size(), flown);
                        });
                        out.add(start);
                    }
                }
                JMenuItem mark = new JMenuItem(marked.contains(phone) ? FleetOps.UNMARK_ITEM : FleetOps.MARK_ITEM);
                mark.addActionListener(e -> {
                    clicks.add("mark " + phone);
                    marked.add(phone);
                });
                out.add(mark);
                return out;
            }

            public GroupLink.Picture picture() {
                return picture;
            }

            public boolean isFollower(String phone) {
                return picture != null && chosen.contains(phone);
            }

            public boolean isMarked(String phone) {
                return marked.contains(phone);
            }

            public void log(String line) {
                log.add(line);
            }

            public void endAsked() {
                ended = true;
            }

            public List<javax.swing.JRootPane> keyPanes() {
                return keyPanes;
            }

            public boolean radioPresent() {
                return false;
            }

            public boolean realLinked() {
                return realLinked;
            }

            public boolean fleetBusy() {
                return fleetBusy;
            }

            public void fleetSwitch(int event) { // 2026-11-27 Q-99 demo: L and C as the radio's switches' events
                switches.add(event);
            }

            public List<String> logLines() { // 2026-11-27 B13a: the window's LOG (here: what the wedge said)
                return new ArrayList<>(log);
            }
        };
    }

    /** 2026-11-27 Q-99 demo: the keys' DISCARD LEAD and CALL RESERVE events, in order. */
    private final List<Integer> switches = new CopyOnWriteArrayList<>();

    /**
     * 2026-11-27 Q-99 demo (the DEMO bench scene): L and C act once per press - Windows repeats a held key's press (after
     * half a second, about 30 a second), and each repeat was a press of its own: a C held a moment long called every
     * reserve. Let go and pressed again: once more.
     */
    @Test
    void aHeldLOrCActsOnceUntilLetGo() throws Exception {
        javax.swing.JRootPane pane = new javax.swing.JRootPane();
        keyPanes = List.of(pane);
        start();
        Runnable c = () -> pane.getActionMap().get("wedge.reserve").actionPerformed(null);
        Runnable cUp = () -> pane.getActionMap().get("wedge.reserve.up").actionPerformed(null);
        Runnable l = () -> pane.getActionMap().get("wedge.discard").actionPerformed(null);
        Runnable lUp = () -> pane.getActionMap().get("wedge.discard.up").actionPerformed(null);
        int reserve = de.droiddrone.pc.FleetSwitches.CALL_RESERVE | 1 << 8, discard = de.droiddrone.pc.FleetSwitches.DISCARD_LEAD;
        SwingUtilities.invokeAndWait(() -> {
            for (int i = 0; i < 6; i++) c.run(); // C held: its press and five repeats
            cUp.run();
        });
        assertEquals(List.of(reserve), switches, "a held C calls one reserve");
        SwingUtilities.invokeAndWait(() -> {
            c.run(); // tapped again
            cUp.run();
            for (int i = 0; i < 4; i++) l.run(); // L held
            lUp.run();
            l.run();
            lUp.run();
        });
        assertEquals(List.of(reserve, reserve, discard, discard), switches, "each press once, a held one once");
    }

    /** Q-99 (safety): the window's fleet logic has drones out (the stand-in window's word). */
    private volatile boolean fleetBusy;

    /** Q-99 (safety): nor while the window's fleet logic has drones out (a real group, a DISPATCH): the gate would cut them. */
    @Test
    void theWedgeDoesntComeUpWhileTheFleetLogicHasDronesOut() throws Exception {
        fleetBusy = true;
        start();
        assertFalse(demo.running());
        assertTrue(fleet.extras().isEmpty());
        assertEquals(DemoGate.FLEET_BUSY, demo.line());
        fleetBusy = false;
        SwingUtilities.invokeAndWait(() -> demo.restart());
        assertTrue(demo.running(), "up once they are in");
    }

    private List<javax.swing.JRootPane> keyPanes = List.of();
    /** Q-99 (safety): a link to a real drone is open (the stand-in window's word; nothing is linked here). */
    private volatile boolean realLinked;

    /**
     * 2026-11-26 (Q-99, safety): with a real drone linked the wedge doesn't come up - its card says so, no drone of it is
     * up or announced (the fleet logic stays on real ground); RESTART once the link has ended brings it up.
     */
    @Test
    void theWedgeDoesntComeUpWhileARealDroneIsLinked() throws Exception {
        realLinked = true;
        start();
        assertFalse(demo.running(), "not up");
        assertNull(demo.drones());
        assertTrue(fleet.extras().isEmpty(), "nothing announced");
        assertEquals(DemoGate.REAL_LINKED, demo.line(), "the card says so");
        assertSame(layer, demo.cardComponent().getParent(), "its card there, with RESTART");
        tick();
        assertTrue(clicks.isEmpty(), "nothing marked");
        SwingUtilities.invokeAndWait(() -> demo.restart());
        assertFalse(demo.running(), "still held while it is linked");
        realLinked = false; // the pilot ended the real link
        SwingUtilities.invokeAndWait(() -> demo.restart());
        assertTrue(demo.running(), "up now");
        assertEquals(WedgeDrones.COUNT, fleet.extras().size());
        assertNotEquals(DemoGate.REAL_LINKED, demo.line());
    }

    /**
     * 2026-11-26 (Q-99): DEMO CONTROLS with the wedge's drones (WedgeDemo.controls): their names in its list, VIRTUAL; the
     * one picked gets its own buttons, and they act on that drone only - its link, its GNSS, its battery, the wind.
     */
    @Test
    void demoControlsReachThePickedWedgeDrone() throws Exception {
        start();
        WedgeDrones d = demo.drones();
        String f = d.names().get(2), other = d.names().get(3);
        DemoControls[] dc = new DemoControls[1];
        SwingUtilities.invokeAndWait(() -> {
            dc[0] = new DemoControls(() -> fleet, WedgeDemo.controls(() -> demo));
            dc[0].content();
        });
        for (String n : d.names()) assertTrue(dc[0].labels().contains(n + "  VIRTUAL"), n + " in the list: " + dc[0].labels());
        SwingUtilities.invokeAndWait(() -> dc[0].select(f));
        java.awt.Component body = dc[0].bodyNow();
        assertTrue(body instanceof WedgeDemo.Controls, "its own buttons: " + body);
        de.droiddrone.pc.air.virt.VirtualFleetPhone p = d.phone(f), q = d.phone(other);
        // 2026-11-27 B13a (Q-99 demo; the DEMO bench scene: three blank lines and an empty log box): its readout, as a
        // fleet drone's - armed, its mode, volts and height; its link; its power and battery
        SwingUtilities.invokeAndWait(() -> dc[0].refresh());
        List<String> shown = dc[0].readoutShown();
        // 2026-11-27 Q-99 demo, shared world: on the ground, disarmed, at the start
        assertTrue(shown.get(0).startsWith("DISARMED   ") && shown.get(0).contains(" V   ") && shown.get(0).endsWith(" m"), shown.toString());
        assertEquals("link   IDLE", shown.get(1), "nothing flies it here, no group: idle");
        assertTrue(shown.get(2).startsWith("power  NORMAL   battery "), shown.toString());
        press(body, "Link cut");
        assertFalse(p.linkUp(), "its 4G cut");
        assertTrue(q.linkUp(), "only the one picked");
        SwingUtilities.invokeAndWait(() -> dc[0].refresh());
        shown = dc[0].readoutShown();
        assertEquals("link   CUT", shown.get(1), "the readout follows it");
        assertTrue(shown.get(3).endsWith(f + ": LINK CUT (demo)"), "its last line in the log box: " + shown.get(3));
        assertFalse(shown.get(3).contains(other + ":"), "only its own lines: " + shown.get(3));
        press(body, "Link back");
        assertTrue(p.linkUp());
        press(body, "GNSS lost");
        assertFalse(p.copter.gnssOk, "no fix");
        assertTrue(q.copter.gnssOk);
        press(body, "GNSS back");
        assertTrue(p.copter.gnssOk);
        press(body, "Low battery");
        assertTrue(p.batteryLow && p.copter.battery <= WedgeDemo.LOW_BATTERY, "its battery low: " + p.copter.battery);
        assertFalse(q.batteryLow);
        // 2026-11-27 B13b (Q-99 demo; FLEET's BATT said 80 % for every wedge drone): its name reply says its own battery
        assertEquals(p.copter.battery, replyBattery(p), 1, "its name reply's battery");
        assertEquals(q.copter.battery, replyBattery(q), 1, "the other's own");
        assertNotEquals(replyBattery(p), replyBattery(q), "not one figure for all");
        press(body, "Full battery");
        assertFalse(p.batteryLow);
        assertEquals(100, p.copter.battery, 1e-9);
        press(body, "Wind");
        assertEquals(WedgeDemo.WIND_MS, p.wind()[0], 1e-9, "wind on it");
        assertEquals(0, q.wind()[0], 1e-9);
        assertTrue(((WedgeDemo.Controls) body).stateText().contains("WIND"), ((WedgeDemo.Controls) body).stateText());
        press(body, "No wind");
        assertEquals(0, p.wind()[0], 1e-9);
        assertTrue(log.stream().anyMatch(l -> l.equals(f + ": LINK CUT (demo)")), "said in the log: " + log);

        // after RESTART the same name is the new drone: the buttons act on that one
        SwingUtilities.invokeAndWait(() -> demo.restart());
        de.droiddrone.pc.air.virt.VirtualFleetPhone fresh = demo.drones().phone(f);
        assertNotSame(p, fresh);
        press(body, "Link cut");
        assertFalse(fresh.linkUp(), "the new one's link cut");
    }

    /** A wedge drone's battery as its name reply says it (FLEET's BATT), asked as the name service asks. */
    private int replyBattery(de.droiddrone.pc.air.virt.VirtualFleetPhone p) throws Exception {
        String key = fleet.key();
        try (java.net.DatagramSocket s = new java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())) {
            s.setSoTimeout(2000);
            byte[] q = de.droiddrone.pc.Names.query(key);
            java.net.InetSocketAddress a = p.address();
            s.send(new java.net.DatagramPacket(q, q.length, a.getAddress(), a.getPort()));
            byte[] buf = new byte[1024];
            java.net.DatagramPacket r = new java.net.DatagramPacket(buf, buf.length);
            s.receive(r);
            de.droiddrone.pc.Names.Reply reply = de.droiddrone.pc.Names.parseReply(r.getData(), r.getLength(), key);
            assertNotNull(reply, "a name reply");
            assertNotNull(reply.status(), "with its status");
            return reply.status().batteryPercent;
        }
    }

    private static void press(java.awt.Component in, String text) throws Exception {
        javax.swing.JButton b = find(in, text.toUpperCase(java.util.Locale.ROOT));
        assertNotNull(b, "a button " + text);
        SwingUtilities.invokeAndWait(b::doClick);
    }

    private static javax.swing.JButton find(java.awt.Component c, String text) {
        if (c instanceof javax.swing.JButton b && (text.equals(b.getText()) || text.equalsIgnoreCase(b.getText()))) return b;
        if (c instanceof java.awt.Container k) {
            for (java.awt.Component child : k.getComponents()) {
                javax.swing.JButton b = find(child, text);
                if (b != null) return b;
            }
        }
        return null;
    }

    private void start() throws Exception {
        fleet = new Fleet(PcConfig.defaults(), null, log::add);
        map = new MapView(new TileCache(dir, "test", false));
        map.setSize(400, 300);
        map.setFollow(false);
        map.centreOn(59.91, 10.73, 17);
        boolean[] up = new boolean[1];
        SwingUtilities.invokeAndWait(() -> {
            demo = new WedgeDemo(host());
            up[0] = demo.start();
        });
        assertTrue(up[0], String.join("\n", log));
    }

    private void tick() throws Exception {
        SwingUtilities.invokeAndWait(() -> demo.tick());
    }

    /**
     * 2026-11-27 Q-99 demo, shared world (the pilot: "Remove the already spawned wedge ... let other drones be called to
     * demonstrate the wedge", "keep all drones around the airport"): all of them on the ground in a row at the window's
     * place (by DEMO's launch point), disarmed; the names known, SAFE TO AUTOLAUNCH pressed on each - nothing else, no
     * CONNECT, no FOLLOW GROUP; the card says what to do. RESTART: all anew on the ground, marked again. The end: nothing left.
     */
    @Test
    void theStartPictureIsAllOnTheGroundMarkedThenRestartAndTheEnd() throws Exception {
        place = new double[]{61.18, 11.36};
        start();
        WedgeDrones d = demo.drones();
        assertEquals(WedgeDrones.COUNT, d.names().size());
        assertEquals(List.of(d.names()), noted, "its drones noted for DEMO's clean-up");
        assertTrue(demo.ticking());
        assertSame(layer, demo.cardComponent().getParent(), "its card on the map window");
        assertNotNull(side, "its side view under the map");
        double[] at = d.place();
        assertEquals(61.18, at[0], 1e-9, "at the window's place, not the map's centre");
        assertEquals(11.36, at[1], 1e-9);
        assertEquals(61.18, map.projection().centerLat(), 1e-6, "the map looks there");
        assertEquals(WedgeDrones.COUNT, fleet.extras().size(), "announced with DEMO's fleet");
        for (int i = 0; i < d.names().size(); i++) {
            String n = d.names().get(i);
            de.droiddrone.pc.air.virt.VirtualFleetPhone p = d.phone(n);
            assertFalse(p.armed(), n + " disarmed");
            synchronized (p.copter) {
                assertTrue(p.copter.landed, n + " on the ground");
                assertEquals(WedgeDrones.GROUND, p.copter.u, 1e-9, n + " on DEMO's ground");
                assertEquals(0, p.copter.n, 1e-9, n + " in the row");
                if (i > 0) assertEquals(WedgeDrones.ROW_GAP_M, p.copter.e - d.phone(d.names().get(i - 1)).copter.e, 1e-9, "25 m apart");
            }
        }

        tick(); // the names known: the marks
        assertEquals(WedgeDemo.Stage.MARK, demo.stage());
        List<String> want = new ArrayList<>();
        for (String r : d.names()) want.add("mark " + r);
        assertEquals(want, clicks, "SAFE TO AUTOLAUNCH on each, and nothing else");
        tick();
        assertEquals(WedgeDemo.Stage.READY, demo.stage());
        assertEquals(WedgeDrones.COUNT + " on the ground, marked. PILOT UAV on one.", demo.line());
        assertNull(demo.sideViewComponent().picture(), "no group yet");
        flown = d.names().get(3); // the pilot took one (PILOT UAV): the card names it, as FLEET does
        assertEquals("Fly " + DroneNames.list(flown) + ". C calls one. " + (WedgeDrones.COUNT - 1) + " left.", demo.line(),
                "the one flown is never called: not counted");
        assertFalse(demo.line().contains("Mobile"), demo.line());
        picture = new GroupLink.Picture(61.18, 11.36, 0, List.of(), 50, 70, 40, 2, flown); // the wedge built round it by calls
        assertEquals("Fly " + DroneNames.list(flown) + ". C calls one. " + (WedgeDrones.COUNT - 1) + " left.", demo.line());
        String own = flown;
        flown = null; // one of DEMO's six flown now (not ArduPilot: the window's flown() says none), the wedge flying
        assertEquals("The wedge flies. C calls one. " + WedgeDrones.COUNT + " left.", demo.line());
        marked.clear(); // every one called
        assertEquals("The wedge flies. None left: RESTART.", demo.line());
        for (String n : d.names()) marked.add(n);
        flown = own;
        tick();
        assertNotNull(demo.sideViewComponent().picture(), "the side view draws the group's picture");
        assertEquals(WedgeDrones.COUNT, demo.sideViewComponent().dots().size());

        // RESTART: all off the window and anew on the ground, the same names, marked again
        List<String> names = d.names();
        SwingUtilities.invokeAndWait(() -> demo.restart());
        assertEquals(List.of(names), forgotten, "all forgotten by the window");
        assertNull(flown, "the link to one of them ended");
        assertNotSame(d, demo.drones());
        assertEquals(names, demo.drones().names(), "the same names again");
        assertEquals(WedgeDemo.Stage.NAMES, demo.stage());
        assertEquals(WedgeDrones.COUNT, fleet.extras().size(), "announced once, not twice");
        for (String n : names) assertFalse(demo.drones().phone(n).armed(), n + " back on the ground, disarmed");
        clicks.clear();
        for (int i = 0; i < 6 && demo.stage() != WedgeDemo.Stage.READY; i++) tick();
        assertEquals(WedgeDemo.Stage.READY, demo.stage(), String.join("\n", log));
        assertEquals(want, clicks, "marked again");

        // the end: everything off
        SwingUtilities.invokeAndWait(() -> demo.close());
        assertEquals(2, forgotten.size());
        assertNull(demo.drones());
        assertFalse(demo.ticking());
        assertNull(demo.cardComponent().getParent(), "the card off");
        assertNull(side, "the side view off");
        assertTrue(fleet.extras().isEmpty(), "nothing announced");
        assertEquals(names.get(0), fleet.claimName(), "its names free again");
        demo = null;
    }

    /**
     * 2026-11-27 B13e (Q-99 demo; the DEMO bench scene: the map's first second at a 200 km scale): a map never centred
     * (Norway, zoom 4.3) opens at the group's zoom round the wedge's place; FOLLOW as it was. A map closer in stays so.
     */
    @Test
    void theMapOpensAtTheGroupsZoom() throws Exception {
        fleet = new Fleet(PcConfig.defaults(), null, log::add);
        map = new MapView(new TileCache(dir, "test", false));
        map.setSize(400, 300);
        double z0 = map.zoom();
        assertTrue(z0 < 6, "a new map looks at a country: " + z0);
        boolean follow = map.isFollowing();
        boolean[] up = new boolean[1];
        SwingUtilities.invokeAndWait(() -> {
            demo = new WedgeDemo(host());
            up[0] = demo.start();
        });
        assertTrue(up[0], String.join("\n", log));
        assertTrue(map.zoom() >= 16, "the group's zoom: " + map.zoom());
        assertEquals(demo.drones().place()[0], map.projection().centerLat(), 1e-6, "round its place");
        assertEquals(demo.drones().place()[1], map.projection().centerLon(), 1e-6);
        assertEquals(follow, map.isFollowing(), "FOLLOW untouched");
        SwingUtilities.invokeAndWait(() -> demo.close());
        demo = null;

        map.centreOn(59.91, 10.73, 18); // closer in already: kept
        SwingUtilities.invokeAndWait(() -> {
            demo = new WedgeDemo(host());
            up[0] = demo.start();
        });
        assertEquals(18, map.zoom(), 1e-9, "not zoomed out");
    }

    /**
     * 2026-11-27 Q-99 demo, shared world: a link of the pilot's own (one of DEMO's six flown here) is never cut - the wedge
     * connects to nothing now: it comes up beside it, marks its drones, and the card says to take one.
     */
    @Test
    void aLinkOfThePilotsOwnIsNeverCut() throws Exception {
        flown = "MobileAlpha";
        start();
        tick();
        tick();
        assertEquals("MobileAlpha", flown, "the pilot's own link stays");
        assertEquals(WedgeDemo.Stage.READY, demo.stage());
        assertEquals(WedgeDrones.COUNT + " on the ground, marked. PILOT UAV on one.", demo.line());
        assertTrue(clicks.stream().allMatch(c -> c.startsWith("mark ")), "only the marks: " + clicks);
    }

    /**
     * W A S D, Q E, R F as a radio's frame for a wedge drone flown here with no radio; none for any other drone; the keys
     * bound on the map window's pane and put back at the end. 2026-11-27 Q-99 demo, shared world (all start on the
     * ground): on the ground the throttle rests at the bottom and ARM is off - the session's sticks go live that way, as
     * with a radio; X flips ARM; R climbs; in the air the throttle rests in the middle (POS HOLD holds); a drone already
     * armed comes into session with ARM on (DISCARD LEAD's new lead: ARM off would land it).
     */
    @Test
    void theKeysStandInForTheSticks() throws Exception {
        javax.swing.JRootPane pane = new javax.swing.JRootPane();
        javax.swing.KeyStroke s = javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_S, 0, false);
        pane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(s, "before");
        keyPanes = List.of(pane);
        start();
        String one = demo.drones().names().get(0), other = demo.drones().names().get(1);
        // 2026-11-27 Q-99 demo (the DEMO bench scene): no radio - the card names the keys, not the radio's buttons
        assertEquals(WedgeDemo.KEYS_HINT, demo.hintText(), "no radio: the card says the keys");
        assertTrue(WedgeDemo.KEYS_HINT.contains("X ARM"), "the card names X");
        assertNull(demo.keySticks("MobileAlpha"), "never for a drone not the wedge's");
        assertArrayEquals(new short[]{1500, 1500, 1500, 1000, 1000, 2000, 1000, 1000}, demo.keySticks(one),
                "on the ground: centred, throttle down, ARM off, POS HOLD");
        SwingUtilities.invokeAndWait(() -> pane.getActionMap().get("wedge.arm").actionPerformed(null)); // X
        SwingUtilities.invokeAndWait(() -> pane.getActionMap().get("wedge.arm.up").actionPerformed(null));
        assertTrue(demo.keysArmOn(), "X: ARM on");
        assertEquals(2000, demo.keySticks(one)[4], "ARM on, the throttle still down");
        assertEquals(1000, demo.keySticks(one)[3]);
        demo.keyForTests(java.awt.event.KeyEvent.VK_W, true);
        demo.keyForTests(java.awt.event.KeyEvent.VK_D, true);
        demo.keyForTests(java.awt.event.KeyEvent.VK_R, true);
        short[] k = demo.keySticks(one);
        assertEquals(1850, k[1], "W: pitch forward");
        assertEquals(1850, k[2], "D: yaw right");
        assertEquals(1850, k[3], "R: up, off the ground too");
        assertEquals(1500, k[0], "no roll");
        demo.keyForTests(java.awt.event.KeyEvent.VK_R, false);
        de.droiddrone.pc.air.virt.VirtualFleetPhone p = demo.drones().phone(one);
        synchronized (p.copter) {
            p.copter.landed = false; // up in the air
            p.copter.u = WedgeDrones.GROUND + 20;
        }
        assertEquals(1500, demo.keySticks(one)[3], "in the air the throttle rests in the middle: it holds");
        demo.keyForTests(java.awt.event.KeyEvent.VK_F, true);
        assertEquals(1150, demo.keySticks(one)[3], "F: down");
        demo.keyForTests(java.awt.event.KeyEvent.VK_F, false);
        // another drone into session (DISCARD LEAD's new lead, armed in the air): ARM as it has it - on
        de.droiddrone.pc.air.virt.VirtualFleetPhone q = demo.drones().phone(other);
        SwingUtilities.invokeAndWait(() -> pane.getActionMap().get("wedge.arm").actionPerformed(null)); // X: off for this one
        SwingUtilities.invokeAndWait(() -> pane.getActionMap().get("wedge.arm.up").actionPerformed(null));
        assertFalse(demo.keysArmOn());
        java.lang.reflect.Field armed = q.getClass().getDeclaredField("armed");
        armed.setAccessible(true);
        armed.set(q, true);
        synchronized (q.copter) {
            q.copter.landed = false;
            q.copter.u = WedgeDrones.GROUND + 50;
        }
        assertEquals(2000, demo.keySticks(other)[4], "an armed drone in session: ARM on at once");
        assertEquals(1500, demo.keySticks(other)[3], "and the throttle in the middle");
        assertTrue(demo.keysBound() > 0, "bound on the map window's pane");
        assertEquals("wedge.key" + java.awt.event.KeyEvent.VK_S, pane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(s));
        SwingUtilities.invokeAndWait(() -> demo.close());
        assertEquals(0, demo.keysBound());
        assertEquals("before", pane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(s), "what was bound there is back");
        assertNull(demo.keySticks(one), "nothing after the end");
        demo = null;
    }

    /**
     * 2026-11-27 Q-99 demo: M moves the keys' mode switch between POS HOLD's two positions - a move (so a mode kept after a
     * take-over in GUIDED ends at POS HOLD, F-215), and never through another mode: both positions are POS HOLD.
     */
    @Test
    void theModeKeyMovesTheSwitchWithinPosHold() throws Exception {
        start();
        String lead = demo.drones().names().get(0);
        int at = 5; // the host's mode switch index (modeIndex above)
        short[] k = demo.keySticks(lead);
        assertEquals(2000, k[at]);
        demo.modeKey();
        short[] m = demo.keySticks(lead);
        assertEquals(WedgeDemo.MODE_KEY_OTHER_US, m[at], "M: the switch moved");
        assertEquals(k[4], m[4], "ARM as it was");
        assertNotEquals(de.droiddrone.pc.RcSession.modeBand(k[at]), de.droiddrone.pc.RcSession.modeBand(m[at]),
                "a band of its own: the session sees a move");
        for (short us : new short[]{k[at], m[at]})
            assertEquals(de.droiddrone.pc.ArduModes.POSHOLD,
                    de.droiddrone.pc.setup.ardu.ArduPlan.DEFAULT_MODES[de.droiddrone.pc.RcSession.modeBand(us)],
                    "both positions are POS HOLD: " + us);
        demo.modeKey();
        assertEquals(2000, demo.keySticks(lead)[at], "M again: back");
        assertTrue(WedgeDemo.KEYS_HINT.contains("M POS HOLD"), "the card names it");
        SwingUtilities.invokeAndWait(() -> demo.close());
        demo = null;
    }

    @Test
    void endOnTheCardEndsDemo() throws Exception {
        start();
        JComponent card = demo.cardComponent();
        SwingUtilities.invokeAndWait(() -> {
            for (java.awt.Component c : allIn(card)) {
                if (c instanceof javax.swing.JButton b && "End".equalsIgnoreCase(b.getText())) b.doClick();
            }
        });
        assertTrue(ended, "END asks the window to end DEMO");
    }

    private static List<java.awt.Component> allIn(java.awt.Container c) {
        List<java.awt.Component> out = new ArrayList<>();
        for (java.awt.Component k : c.getComponents()) {
            out.add(k);
            if (k instanceof java.awt.Container cc) out.addAll(allIn(cc));
        }
        return out;
    }
}
