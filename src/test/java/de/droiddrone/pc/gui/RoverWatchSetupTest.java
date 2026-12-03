package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 9 (R3, the pilot: "When the user selects overwatch in rover mode they get the option to select static overwatch
 * or sweep overwatch"): OVERWATCH pressed with a rover connected here asks STATIC or SWEEP first (the drone's button and
 * FLEET's alike, through the window's one OVERWATCH path); a drone is not asked (nothing changes for it). STATIC: the
 * rover holds its view (HOLD) and the watch starts the drone's way. SWEEP: ZONES 1-8 and TIME IN EACH ZONE, CONFIRM asks
 * the rover to choose zones (a running watch is stopped first); the last zone starts the watch the same way, without
 * asking again. Offscreen pictures of both pages go to round9\ (not the repo).
 */
class RoverWatchSetupTest {
    long now = 50_000;
    final List<RoverWire.Set> sets = new CopyOnWriteArrayList<>();
    final List<String> calls = new CopyOnWriteArrayList<>();
    boolean ground = true, padThere = true;

    final RoverLinkPort port = new RoverLinkPort() {
        public boolean send(byte id, byte[] p) {
            if (id == RoverWire.ROVER_SET) sets.add(RoverWire.Set.decode(p, 0, p.length));
            return true;
        }
        public boolean stop() { return true; }
        public boolean go() { return true; }
        public int mode() { return -1; }
        public boolean isGroundVehicle() { return ground; }
    };
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now),
            new GamepadInput(new GamepadInput.Source() {
                public List<de.droiddrone.pc.Joystick.Info> pads() { return List.of(); }
                public de.droiddrone.pc.rover.PadState read(de.droiddrone.pc.Joystick.Info pad) { return null; }
                public boolean isPad(de.droiddrone.pc.Joystick.Info info) { return false; }
            }), () -> RoverDriving.Pick.AUTO, () -> now);
    RoverDriving connected = driving;

    final RoverWatchSetup setup = new RoverWatchSetup(new RoverWatchSetup.Host() {
        public RoverDriving driving() { return connected; }
        public boolean padThere() { return padThere; }
        public void start() { calls.add("start"); }
        public void stop() { calls.add("stop"); }
        public void log(String line) { calls.add("log " + line); }
        public void refused(JComponent near, String title, String text) { calls.add("refused " + title); }
    });

    void rover(int power, int views, int sweepS) {
        RoverWire.State s = new RoverWire.State();
        s.throttleLimitPct = DriveInput.START_LIMIT_PCT;
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(power, 1, power == RoverParkWire.Park.OVERWATCH
                ? RoverParkWire.OVERWATCH_SWEEP : 0, 0, views, 0, sweepS, RoverParkWire.OVERWATCH_SWEEP).encode());
        driving.drive().onRoverState(s);
    }

    static List<String> rows(JPopupMenu m) {
        List<String> out = new ArrayList<>();
        for (Component c : m.getComponents()) if (c instanceof JMenuItem i) out.add(i.getText().replaceAll("<[^>]*>", " ").trim().replaceAll("\\s+", " "));
        return out;
    }

    static JMenuItem row(JPopupMenu m, String startsWith) {
        for (Component c : m.getComponents())
            if (c instanceof JMenuItem i && i.getText().replaceAll("<[^>]*>", "").startsWith(startsWith)) return i;
        throw new AssertionError(startsWith + " not in " + rows(m));
    }

    boolean asked(int item, int value) {
        return sets.stream().anyMatch(x -> x.item == item && x.value == value);
    }

    @Test
    void aDroneIsNotAsked() throws Exception {
        ground = false;
        JButton b = new JButton("OVERWATCH");
        SwingUtilities.invokeAndWait(() -> assertFalse(setup.asks(b), "a drone's OVERWATCH as ever"));
        connected = null;
        SwingUtilities.invokeAndWait(() -> assertFalse(setup.asks(b), "nothing connected: as ever (refused or queued)"));
        assertTrue(calls.isEmpty() && sets.isEmpty());
    }

    @Test
    void staticHoldsAndStartsTheDronesWayOnce() throws Exception {
        rover(RoverParkWire.Park.NORMAL, 0, 20);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu q = setup.question();
            assertEquals(List.of("STATIC The camera holds its view. Always listening", "SWEEP The camera turns between zones you aim"), rows(q));
            row(q, "STATIC").doClick();
        });
        assertTrue(asked(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_HOLD), "HOLD asked " + sets.size());
        assertEquals(List.of("start"), calls.stream().filter(c -> !c.startsWith("log")).toList(), "started as a drone's");
        JButton b = new JButton("OVERWATCH");
        SwingUtilities.invokeAndWait(() -> assertFalse(setup.asks(b), "the start itself is not asked again"));
    }

    @Test
    void staticOnARunningWatchOnlyHolds() throws Exception {
        rover(RoverParkWire.Park.OVERWATCH, 3, 30);
        SwingUtilities.invokeAndWait(() -> row(setup.question(), "STATIC").doClick());
        assertTrue(asked(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_HOLD));
        assertFalse(calls.contains("start"), "it watches already: it only holds now");
    }

    @Test
    void sweepConfirmAsksTheZonesAndTheLastZoneStartsTheWatch() throws Exception {
        rover(RoverParkWire.Park.OVERWATCH, 3, 30);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu p = setup.sweepPage();
            assertEquals(List.of("ZONES How many views it turns between", "TIME IN EACH ZONE The camera settles 3 s in each",
                    "CONFIRM Then aim each zone and press A", "BACK"), rows(p));
            assertEquals(3, setup.zonesChosen(), "the rover's own count to begin with");
            assertEquals(30, setup.secondsChosen());
            setup.choose(4, 60);
            row(p, "CONFIRM").doClick();
        });
        assertTrue(calls.contains("stop"), "the running watch stopped first");
        assertTrue(asked(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(4, 60)), "the rover asked to choose 4 zones of 60 s");
        assertFalse(calls.contains("start"));

        // the rover asks the zones, A takes them (PadZonesTest), the last one ends it: the watch starts by itself
        RoverWire.State s = new RoverWire.State();
        s.throttleLimitPct = DriveInput.START_LIMIT_PCT;
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(0, 1, 0, 0, 0, 0, 60, 2, 4, 4, 0, 6).encode());
        driving.drive().onRoverState(s);
        setup.follow();
        driving.zones().tick(true);
        s = new RoverWire.State();
        s.throttleLimitPct = DriveInput.START_LIMIT_PCT;
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(0, 1, 0, 0, 4, 0, 60, 2, 0, 0, RoverParkWire.ENDED_DONE, 6).encode());
        driving.drive().onRoverState(s);
        driving.zones().tick(true);
        SwingUtilities.invokeAndWait(() -> {});
        assertEquals(1, calls.stream().filter("start"::equals).count(), "started once, without asking again " + calls);
    }

    @Test
    void sweepWithoutThePadIsRefusedWithWhy() throws Exception {
        rover(RoverParkWire.Park.NORMAL, 0, 20);
        padThere = false;
        SwingUtilities.invokeAndWait(() -> row(setup.sweepPage(), "CONFIRM").doClick());
        assertTrue(calls.contains("refused NEEDS THE PAD: A TAKES EACH ZONE"), calls.toString());
        assertFalse(sets.stream().anyMatch(x -> x.item == RoverParkWire.SET_ZONES), "nothing asked");
    }

    @Test
    void picturesOfBothPages() throws Exception {
        rover(RoverParkWire.Park.NORMAL, 3, 20);
        File dir = new File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round9");
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            for (JPopupMenu m : new JPopupMenu[]{setup.question(), setup.sweepPage()}) {
                m.setSize(m.getPreferredSize());
                m.doLayout();
                for (Component c : m.getComponents()) c.doLayout();
                BufferedImage img = new BufferedImage(m.getWidth(), m.getHeight(), BufferedImage.TYPE_INT_RGB);
                Graphics2D g = img.createGraphics();
                m.printAll(g);
                g.dispose();
                assertTrue(m.getWidth() > 200 && m.getHeight() > 80, m.getSize().toString());
                if (dir.isDirectory()) {
                    try {
                        javax.imageio.ImageIO.write(img, "png", new File(dir, "r3-question-" + (rows(m).get(0).startsWith("STATIC") ? "1" : "2-sweep") + ".png"));
                    } catch (java.io.IOException e) {
                        throw new RuntimeException(e);
                    }
                }
            }
        });
    }
}
