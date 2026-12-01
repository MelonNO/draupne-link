package de.droiddrone.pc.gui;

import de.droiddrone.pc.Connection;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FleetManager;
import de.droiddrone.pc.NameService;
import de.droiddrone.pc.NameServiceAccess;
import de.droiddrone.pc.Names;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.overwatch.ClipIndex;
import de.droiddrone.pc.overwatch.OverwatchHub;
import de.droiddrone.pc.setup.Tailscale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.AbstractButton;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (F-218, the pilot's SITL session, 16:32: OVERWATCH queued for MobileYankee and MobileZulu and never taken;
 * "From the map: connecting to MobileZulu", then "Waiting for the phone..." for good): the lab's fleet-only drones -
 * ArduPilot SITL with a PC-side stand-in, no phone app - answer the name query as "ArduPilot SITL" for their device. Such a
 * drone's FLEET row has PILOTED and its power modes grey with "Fleet-only: no phone app to fly" (a press shakes, nothing
 * asked), no mode is queued for it, and the map's right-click CONNECT is greyed with the same words.
 */
class FleetOnlyTest {
    @TempDir
    Path dir;

    private static final String VERSION = "2.3.0-pc.65-fleet"; // the stand-in's, and the phone app's own

    private static Names.Entry entry(String ip, String device) {
        return new Names.Entry("MobileZulu", Names.Kind.PHONE, ip, device, "", VERSION, 0, true);
    }

    @Test
    void onlyTheLabsStandInsOnLoopbackAreFleetOnly() {
        assertTrue(entry("127.0.0.103", Names.FLEET_ONLY_DEVICE).fleetOnly(), "the lab's fleet-only drone");
        assertFalse(entry("127.0.0.100", "Android phone").fleetOnly(), "a phone of the lab (the phone app in an emulator)");
        assertFalse(entry("127.0.0.104", de.droiddrone.pc.fleet.ArduShow.DEVICE).fleetOnly(), "the DEMO's drones take a pilot's session");
        assertFalse(entry("100.64.0.7", Names.FLEET_ONLY_DEVICE).fleetOnly(), "never a drone off this PC's loopback");
        assertFalse(entry("127.0.0.105", null).fleetOnly(), "a device not said");
    }

    // ------------------------------------------------------------------ FLEET's row

    private static FleetCards.Card card(String note) {
        return new FleetCards.Card("MobileZulu", true, MapView.Kind.ACTIVE, "ACTIVE", 3.8, 0, 60, false, -1, 5, 2_000, 3, 1, 9, 0, 0,
                FleetCards.NO_TEMP, FleetCards.NO_TEMP, null, note, -1);
    }

    private static AbstractButton find(Container c, String text) {
        for (Component k : c.getComponents()) {
            if (k instanceof AbstractButton b && text.equals(b.getText())) return b;
            if (k instanceof Container inner) {
                AbstractButton f = find(inner, text);
                if (f != null) return f;
            }
        }
        return null;
    }

    @Test
    void itsRowHasPilotedAndThePowerModesGreyAndAPressAsksNothing() throws Exception {
        Theme.install();
        List<String> calls = new CopyOnWriteArrayList<>(), refused = new CopyOnWriteArrayList<>();
        FleetManagementPanel p = new FleetManagementPanel(new FleetManagementPanel.Actions() {
            public void mode(String phone, int mode, int intervalMin) {
                calls.add("mode " + mode);
            }

            public void clips(String phone) {
            }

            public void cancel(String phone) {
                calls.add("cancel");
            }

            public void connect(String phone) {
                calls.add("connect");
            }

            public void refused(String phone, String word, String text) {
                refused.add(word + ": " + text);
            }
        });
        SwingUtilities.invokeAndWait(() -> p.setCards(List.of(card(FleetCards.FLEET_ONLY))));
        List<AbstractButton> modes = new ArrayList<>();
        for (String t : List.of("PILOTED", "STANDBY", "OVERWATCH", "DEEP SLEEP")) {
            AbstractButton b = find(p, t);
            assertNotNull(b, t);
            assertEquals(Theme.MUTED, b.getForeground(), t + ": grey");
            assertEquals(FleetCards.FLEET_ONLY, b.getToolTipText(), t + ": why, on it");
            modes.add(b);
        }
        for (AbstractButton b : modes) SwingUtilities.invokeAndWait(b::doClick);
        assertTrue(calls.isEmpty(), "nothing asked of a drone with no phone app: " + calls);
        assertEquals(4, refused.size(), "each press said: " + refused);
        assertTrue(refused.stream().allMatch(r -> r.endsWith(FleetCards.FLEET_ONLY)), refused.toString());
        assertEquals("Fleet-only: no phone app to fly", FleetCards.FLEET_ONLY, "short, as the pilot asked");
        // a drone with its phone app: as before - red, and PILOTED asks to connect
        SwingUtilities.invokeAndWait(() -> p.setCards(List.of(card(null))));
        AbstractButton piloted = find(p, "PILOTED");
        assertEquals(Theme.ACCENT, piloted.getForeground());
        SwingUtilities.invokeAndWait(piloted::doClick);
        assertEquals(List.of("connect"), calls);
    }

    // ------------------------------------------------------------------ the map's right-click

    private static JMenuItem connectItem(JPopupMenu m) {
        for (Component c : m.getComponents()) {
            if (c instanceof JMenuItem i && i.getText().startsWith("Connect to")) return i;
        }
        return null;
    }

    @Test
    void theMapsConnectIsGreyedWithWhy() {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(400, 300);
        map.centreOn(61.1859, 11.3738, 15);
        List<String> asked = new ArrayList<>();
        map.setNetDrones(List.of(new MapView.NetDrone("MobileZulu", 61.1859, 11.3738, "VIRTUAL - ACTIVE", MapView.Kind.ACTIVE, false, null)),
                (n, watch) -> asked.add(n));
        map.setFleetOnly(n -> n.equals("MobileZulu"));
        JMenuItem connect = connectItem(map.menu(200, 150));
        assertNotNull(connect, "its CONNECT still listed");
        assertFalse(connect.isEnabled(), "greyed");
        assertEquals("Connect to MobileZulu - " + FleetCards.FLEET_ONLY, connect.getText());
        map.setFleetOnly(n -> false); // a phone drone: as before
        connect = connectItem(map.menu(200, 150));
        assertTrue(connect.isEnabled());
        assertEquals("Connect to MobileZulu and fly", connect.getText());
        connect.doClick();
        assertEquals(List.of("MobileZulu"), asked);
    }

    // ------------------------------------------------------------------ FLEET's books: its card, and no mode queued

    @Test
    void itsCardSaysSoAndNoModeIsQueuedForIt() throws Exception {
        PcConfig config = PcConfig.defaults();
        Names names = new Names(config, m -> m.forEach(config::set));
        List<String> log = new CopyOnWriteArrayList<>();
        Map<String, String> saved = new HashMap<>();
        Tailscale.Status network = new Tailscale.Status(true, true, "Running", "", "127.0.0.2", "this-pc", List.of());
        try (DatagramSocket phone = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            NameService nameService = new NameService(config, names, () -> network, phone.getLocalPort(), false, m -> m.forEach(config::set), log::add);
            NameServiceAccess.noVirtualFleet(nameService);
            OverwatchHub hub = new OverwatchHub(new ClipIndex(dir));
            try {
                FleetManager fleet = new FleetManager(config.getKey(), 7777, "", saved::putAll, log::add);
                PowerController power = new PowerController(new PowerController.Host() {
                    public String nameAt(String ip) {
                        return names.nameAt(ip);
                    }

                    public boolean observed(String name) {
                        return false;
                    }

                    public void observedCheckIn(String ip, String name) {
                    }

                    public void logLater(String line) {
                        log.add(line);
                    }

                    public void saveAsleep(String s) {
                    }
                }, System::currentTimeMillis);
                FleetController fleets = new FleetController(fleet, config, names, nameService, hub, power, new ConcurrentHashMap<>(),
                        new ConcurrentHashMap<>(), new FleetController.Host() {
                    public Connection connection() {
                        return null;
                    }

                    public int detectionFor(String phone) {
                        return 2;
                    }

                    public boolean mutedFor(String phone) {
                        return false;
                    }

                    public void saveWatched() {
                    }

                    public void logLine(String text) {
                        log.add(text);
                    }

                    public MapWindow mapWindowIfOpened() {
                        return null;
                    }
                });
                // as the lab's stand-in answers (SitlFleetMain.answerName), and a phone of the lab beside it
                names.seen(new Names.Reply(Names.Kind.PHONE, "MobileZulu", Names.FLEET_ONLY_DEVICE, VERSION), "127.0.0.103", "");
                names.seen(new Names.Reply(Names.Kind.PHONE, "MobileNovember", "Android phone", VERSION), "127.0.0.100", "");
                SwingUtilities.invokeAndWait(() -> { });
                Map<String, FleetCards.Card> cards = new HashMap<>();
                for (FleetCards.Card c : fleets.cards()) cards.put(c.name(), c);
                assertEquals(FleetCards.FLEET_ONLY, cards.get("MobileZulu").note(), "its card: " + cards.get("MobileZulu"));
                assertNotEquals(FleetCards.FLEET_ONLY, cards.get("MobileNovember").note(), "a phone's card");
                assertEquals(FleetCards.FLEET_ONLY, fleets.requestWhy("MobileZulu", ControlLink.POWER_OVERWATCH, 5), "refused");
                assertNull(fleet.wanted("MobileZulu"), "never queued");
                assertTrue(log.stream().noneMatch(l -> l.contains("queued for MobileZulu")), log.toString());
            } finally {
                nameService.stop();
                hub.close();
            }
        }
    }
}
