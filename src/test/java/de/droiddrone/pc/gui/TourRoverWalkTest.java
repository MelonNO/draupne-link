package de.droiddrone.pc.gui;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.pc.fleet.Fleet;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JRootPane;

import org.junit.jupiter.api.Test;

/**
 * Round 11 (the pilot: "The tour brakes when the rover part"; his log of 3 Dec 15:08: "Tour: step 28 (ROVERS) skipped:
 * not on screen." then "ended at step 29 (CONTROL ROVER): closed with the X."). The rover steps walked as the tour's
 * engine walks them (skip, before, transition, the lit control on screen - Tour.notShowing, the same rule - then what
 * the step waits for, done by the made-up pilot) on a made-up window: a LINK card whose device list and CONNECT AS are
 * hidden while a link is up, ROVER in the menu bar once a rover is chosen, OVERWATCH while connected. The rover is a
 * made-up one here (TourRoverStartTest makes the real one).
 */
class TourRoverWalkTest {
    static final String ROVER = "RoverZulu";

    /** The made-up window: the LINK card, the menu bar, the video; what the tour's steps read of it. */
    static class Window implements TourRover.Screen {
        boolean linked;
        String mode = "PILOT", chosen = "", connectedTo;
        boolean menuOpen;
        final List<String> log = new ArrayList<>(), told = new ArrayList<>(), traced = new ArrayList<>();
        final JRootPane root = new JRootPane(); // never in a window: nothing on the screen
        // the LINK card's fields: hidden while any link is up (MainWindow.setLinkEditable)
        final JComboBox<String> devices = new JComboBox<>() {
            @Override
            public boolean isShowing() {
                return isVisible() && !linked;
            }
        };
        final JComboBox<String> modes = new JComboBox<>() {
            @Override
            public boolean isShowing() {
                return isVisible() && !linked;
            }
        };
        final JButton connect = shown(new JButton("PILOT UAV"));
        final JButton overwatch = new JButton("Overwatch") {
            @Override
            public boolean isShowing() {
                return isVisible() && linked; // the power row: while connected (the tour hides it otherwise)
            }
        };
        final JPanel header = new JPanel() {
            @Override
            public boolean isShowing() {
                return menuOpen;
            }
        };
        final JButton roverTab = new JButton("Rover") {
            @Override
            public boolean isShowing() {
                return isVisible() && menuOpen;
            }
        };
        final JPanel video = new JPanel() {
            @Override
            public boolean isShowing() {
                return true;
            }
        };

        Window() {
            root.setSize(1366, 768);
            root.getContentPane().setLayout(null);
            video.setBounds(0, 40, 1280, 720);
            root.getContentPane().add(video);
            header.add(new JButton("Setup"));
            header.add(roverTab);
            roverTab.setVisible(false);
        }

        static JButton shown(JButton b) {
            return new JButton(b.getText()) {
                @Override
                public boolean isShowing() {
                    return isVisible();
                }
            };
        }

        /** RoverMenu's tick: ROVER while a rover is chosen or connected. */
        void tick() {
            roverTab.setVisible(chosen.startsWith("Rover") || connectedTo != null && connectedTo.startsWith("Rover"));
        }

        void press() { // the connect button: ends a link, or opens one to the device chosen
            if (linked) {
                linked = false;
                connectedTo = null;
            } else {
                linked = true;
                connectedTo = chosen;
            }
        }

        @Override public JComponent deviceList() { return devices; }
        @Override public JComponent modeList() { return modes; }
        @Override public JComponent connectButton() { return connect; }
        @Override public JComponent video() { return video; }
        @Override public JComponent header() { return header; }
        @Override public JComponent overwatchButton() { return overwatch; }
        @Override public String chosen() { return chosen; }
        @Override public boolean controlling(String name) {
            return linked && "PILOT".equals(mode) && name != null && name.equalsIgnoreCase(connectedTo);
        }
        @Override public boolean linked() { return linked; }
        @Override public boolean pilotMode() { return "PILOT".equals(mode); }
        @Override public void openMenu() { menuOpen = true; }
        @Override public void closeMenus() { }
        @Override public void log(String line) { log.add(line); }
        @Override public void tell(String text) { told.add(text); }
        @Override public void traces(List<String> names) { traced.addAll(names); }
        @Override public void forget(List<String> names) { }
        @Override public Fleet tourFleet() { return null; }
        @Override public Fleet roverFleet(boolean mayAsk) { return null; }
    }

    /** The rover part with a made-up rover: up at once (or refused), armed as the made-up pilot says. */
    static final class MadeUp extends TourRover {
        boolean up, armed, refuse;

        MadeUp(Window w) {
            super(w);
        }

        @Override
        boolean startLater(boolean mayAsk) {
            if (refuse) return false;
            up = true;
            return true;
        }

        @Override
        boolean failed() {
            return false; // asked at ROVERS: not known before it
        }

        @Override
        boolean started() {
            return up;
        }

        @Override
        String name() {
            return up ? TourRoverWalkTest.ROVER : null; // not TourRover.ROVER, which a subclass sees first
        }

        @Override
        boolean armed() {
            return armed;
        }
    }

    /** What became of each step: walked, skipped (its skip), or "not on screen" / "not shown" (the engine skips it then). */
    static Map<String, String> walk(List<Tour.Step> steps, Map<String, Runnable> pilot, Runnable tick) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (Tour.Step s : steps) {
            tick.run();
            if (s.skip != null && s.skip.getAsBoolean()) {
                out.put(s.title, "skipped");
                continue;
            }
            if (s.before != null) s.before.run();
            if (s.transition != null) {
                boolean[] ready = {false};
                s.transition.accept(() -> ready[0] = true);
                assertTrue(ready[0], s.title + ": its transition called back");
            }
            tick.run();
            String why = Tour.notShowing(s.anchor.get());
            if (why != null) {
                out.put(s.title, why);
                continue;
            }
            if (s.live != null) assertNotNull(s.live.get(), s.title + ": its live area");
            if (s.waitFor != null && !s.waitFor.getAsBoolean()) {
                Runnable act = pilot.get(s.title);
                assertNotNull(act, s.title + " waits for \"" + s.waitText + "\": the walk has no press for it");
                act.run();
                tick.run();
                assertTrue(s.waitFor.getAsBoolean(), s.title + ": done once the pilot did what it asks");
            }
            if (s.onNext != null) s.onNext.run();
            if (s.after != null) s.after.run();
            out.put(s.title, "walked");
        }
        return out;
    }

    static Map<String, Runnable> pilot(Window w, MadeUp r) {
        Map<String, Runnable> p = new HashMap<>();
        p.put("END THE LINK", w::press);
        p.put("PILOT MODE", () -> w.mode = "PILOT");
        p.put("ROVERS", () -> w.chosen = ROVER);
        p.put("CONTROL ROVER", w::press);
        p.put("ARM", () -> r.armed = true);
        p.put("DISARM", () -> r.armed = false);
        p.put("DISCONNECT", w::press);
        return p;
    }

    static final List<String> ALL = List.of("END THE LINK", "PILOT MODE", "ROVERS", "CONTROL ROVER", "ROVER", "THE PICTURE",
            "ARM", "DRIVE", "SWITCHES", "THROTTLE LIMIT", "ROVER CAMERA", "TRACK", "TILT", "DISARM", "OVERWATCH", "DISCONNECT");

    /**
     * The pilot's 15:08: the spectator steps leave this PC watching the virtual pilot PC, in SPECTATOR. The device list
     * was then inside the hidden LINK fields (ROVERS "not on screen") and CONTROL ROVER's button said STOP WATCHING with
     * a list of pilot PCs only. Now the rover part asks to end the link and for PILOT first, and walks to its end.
     */
    @Test
    void afterTheSpectatorStepsTheRoverPartWalksToItsEnd() {
        Window w = new Window();
        w.linked = true;
        w.mode = "SPECTATOR";
        w.chosen = "PCEcho";
        w.connectedTo = "PCEcho";
        MadeUp r = new MadeUp(w);
        Map<String, String> got = walk(r.steps(), pilot(w, r), w::tick);
        Map<String, String> want = new java.util.LinkedHashMap<>();
        for (String t : ALL) want.put(t, "walked");
        assertEquals(want, got);
        assertFalse(w.linked, "the link ended at the end");
    }

    /** A pilot's everyday start (no link, PILOT): nothing asked that is so already. */
    @Test
    void fromAnEverydayStartNothingIsAskedThatIsSoAlready() {
        Window w = new Window();
        MadeUp r = new MadeUp(w);
        Map<String, String> got = walk(r.steps(), pilot(w, r), w::tick);
        assertEquals("skipped", got.get("END THE LINK"));
        assertEquals("skipped", got.get("PILOT MODE"));
        for (String t : ALL.subList(2, ALL.size())) assertEquals("walked", got.get(t), t + ": " + got);
    }

    /** No rover (refused): ROVERS is not on screen (skipped by the engine), every step after it skipped. */
    @Test
    void withoutItsRoverTheRestIsSkipped() {
        Window w = new Window();
        MadeUp r = new MadeUp(w);
        r.refuse = true;
        Map<String, String> got = walk(r.steps(), pilot(w, r), w::tick);
        assertEquals("not on screen", got.get("ROVERS"));
        for (String t : ALL.subList(3, ALL.size())) assertEquals("skipped", got.get(t), t + ": " + got);
    }

    /** The steps a rover pilot must know (the pilot's list of round 11): each in the rover part, in this order. */
    @Test
    void theRoverPartCoversWhatADriverMustKnow() {
        Window w = new Window();
        List<String> titles = new ArrayList<>();
        for (Tour.Step s : new MadeUp(w).steps()) titles.add(s.title);
        assertEquals(ALL, titles);
        for (Tour.Step s : new MadeUp(w).steps()) assertEquals(TourRover.FEATURE, s.feature, s.title + ": a rover step");
    }
}
