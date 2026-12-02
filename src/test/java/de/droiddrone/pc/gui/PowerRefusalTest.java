package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FleetManager;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-176 (2026-11-26, the SITL lab, LabPowerScenario.sleepButtonsInTheAir): "refused without a word on screen" - the
 * LINK card's OVERWATCH with the drone armed, and FLEET's OVERWATCH on the drone flown here; FLEET's DEEP SLEEP there
 * shook the LINK card's button and said why in the main window; FLEET's other refusals went under the whole panel. Now
 * every refusal of DEEP SLEEP, OVERWATCH, STANDBY and CHECK EVERY is said where it was pressed: the control pressed
 * shakes (never another window's), its words under it - or over it, with no room under - in its own window, and a line
 * in the log. The windows count as on screen without being put there (displayable, never shown: nothing on the screen).
 */
class PowerRefusalTest {
    private static final String PHONE = "MobileAlpha", ELSEWHERE = "MobileBravo";

    // ------------------------------------------------------------------ where the words go

    /**
     * The lab's LINK card: OVERWATCH is the right one of the two sleep buttons, the video right of the card. Its notice,
     * 380 px from the button's left edge, ran over the video - and was not shown at all. Now it goes from the button's
     * right edge.
     */
    @Test
    void overwatchOnTheLinkCardSaysWhyBesideTheVideo() throws Exception {
        onEdt(() -> {
            Theme.install();
            Main main = new Main();
            try {
                // as askPower put it up before F-176 (the notice itself: where it goes)
                new LockedNotice(main.overwatch, main.video, "ARMED", "No sleep while the drone is armed: disarm first.").pop();
                List<LabNoticeAccess.Notice> said = LabNoticeAccess.notices(main.window);
                assertEquals(1, said.size(), "the words are up in the main window: " + said);
                assertEquals("ARMED", said.get(0).title());
                Component layer = main.window.getLayeredPane();
                LockedNotice n = notices(main.window).get(0);
                Rectangle b = SwingUtilities.convertRectangle(main.overwatch.getParent(), main.overwatch.getBounds(), layer);
                Rectangle v = SwingUtilities.convertRectangle(main.video.getParent(), main.video.getBounds(), layer);
                assertFalse(n.getBounds().intersects(v), "never over the video: " + n.getBounds() + ", video " + v);
                assertTrue(n.getY() >= b.y + b.height, "under OVERWATCH: " + n.getBounds() + ", button " + b);
                assertTrue(n.getX() <= b.x + b.width / 2 && n.getX() + n.getWidth() >= b.x + b.width / 2, "its tip at the button: " + n.getBounds());
            } finally {
                close(main.window);
            }
        });
    }

    /**
     * FLEET's buttons sit low in the map window; with no room under one (a small window), its notice was not shown. Now
     * it goes over the button. Here: the card's own "not now" (the lab's MobileBravo, HOLDING).
     */
    @Test
    void aFleetButtonWithNoRoomUnderItSaysWhyOverIt() throws Exception {
        onEdt(() -> {
            Theme.install();
            MapSide map = new MapSide(new FleetManagementPanel.Actions() {
                @Override
                public void mode(String phone, int mode, int intervalMin) {
                    fail("a card's note refuses here, nothing asked");
                }

                @Override
                public void clips(String phone) {
                }

                @Override
                public void cancel(String phone) {
                }
            }, false, card(ELSEWHERE, "ACTIVE", "HOLDING"));
            try {
                AbstractButton watch = map.button("OVERWATCH");
                watch.doClick();
                List<LabNoticeAccess.Notice> said = LabNoticeAccess.notices(map.window);
                assertEquals(1, said.size(), "the words are up in the map window: " + said);
                assertEquals("NOT NOW - HOLDING", said.get(0).title() + " - " + said.get(0).text());
                LockedNotice n = notices(map.window).get(0);
                Rectangle b = SwingUtilities.convertRectangle(watch.getParent(), watch.getBounds(), map.window.getLayeredPane());
                assertTrue(n.getY() + n.getHeight() <= b.y, "over OVERWATCH, no room under it: " + n.getBounds() + ", button " + b);
                assertTrue(n.getX() <= b.x + b.width / 2 && n.getX() + n.getWidth() >= b.x + b.width / 2, "its tip at the button: " + n.getBounds());
            } finally {
                close(map.window);
            }
        });
    }

    // ------------------------------------------------------------------ the LINK card

    /** The LINK card's refusals, in askPower's order - and STANDBY says standby, not sleep. */
    @Test
    void theLinkCardsRefusalsSayWhy() {
        int sleep = ControlLink.POWER_DEEP_SLEEP, watch = ControlLink.POWER_OVERWATCH, standby = ControlLink.POWER_STANDBY;
        assertArrayEquals(new String[]{"ARMED", "No sleep while the drone is armed: disarm first."},
                MainWindow.powerRefusal(watch, -1, PHONE, true, false, false, true, true), "OVERWATCH in the air");
        assertArrayEquals(new String[]{"ARMED", "No sleep while the drone is armed: disarm first."},
                MainWindow.powerRefusal(sleep, -1, PHONE, true, false, false, true, true), "DEEP SLEEP in the air");
        assertArrayEquals(new String[]{"ARMED", "No standby while the drone is armed: disarm first."},
                MainWindow.powerRefusal(standby, -1, PHONE, true, false, false, true, true), "STANDBY in the air");
        assertArrayEquals(new String[]{"ALREADY OVERWATCH", "MobileAlpha is already in OVERWATCH."},
                MainWindow.powerRefusal(watch, watch, PHONE, false, false, false, true, false));
        assertArrayEquals(new String[]{"WAIT", "The drone is changing mode."},
                MainWindow.powerRefusal(sleep, -1, PHONE, true, false, false, false, true), "a mode change under way comes first");
        assertNull(MainWindow.powerRefusal(sleep, -1, PHONE, true, false, false, true, false), "disarmed: asked of the phone");
        assertNull(MainWindow.powerRefusal(watch, -1, PHONE, false, false, false, true, true), "not connected: queued, FLEET's refusals then");
        assertNull(MainWindow.powerRefusal(watch, -1, PHONE, true, false, true, true, true), "its phone asleep: queued");
        assertNull(MainWindow.powerRefusal(standby, standby, PHONE, false, false, false, true, false), "STANDBY again: woken to it");
    }

    /** Each LINK card button refused says it under itself, in the main window; it shakes, the other doesn't; the log has it. */
    @Test
    void theLinkCardsRefusalsAreSaidAtTheButtonPressed() throws Exception {
        onEdt(() -> {
            Theme.install();
            Main main = new Main();
            List<String> log = new ArrayList<>();
            try {
                String[] no = MainWindow.powerRefusal(ControlLink.POWER_OVERWATCH, -1, PHONE, true, false, false, true, true);
                assertTrue(MainWindow.sayRefused(main.overwatch, main.video, PHONE, "OVERWATCH", no[0], no[1], log::add), "the words are up");
                assertSaidAt(main.window, main.overwatch, main.video, "ARMED");
                assertTrue(NotPossible.shaking(main.overwatch), "OVERWATCH shakes");
                assertFalse(NotPossible.shaking(main.deepSleep), "DEEP SLEEP doesn't");
                // pressed again: its words once, not twice
                MainWindow.sayRefused(main.overwatch, main.video, PHONE, "OVERWATCH", no[0], no[1], log::add);
                assertEquals(1, LabNoticeAccess.notices(main.window).size(), "one notice a button: " + LabNoticeAccess.notices(main.window));

                no = MainWindow.powerRefusal(ControlLink.POWER_DEEP_SLEEP, -1, PHONE, true, false, false, true, true);
                assertTrue(MainWindow.sayRefused(main.deepSleep, main.video, PHONE, "DEEP SLEEP", no[0], no[1], log::add));
                assertSaidAt(main.window, main.deepSleep, main.video, "ARMED");
                assertTrue(NotPossible.shaking(main.deepSleep));
                assertEquals(List.of("MobileAlpha: OVERWATCH refused - No sleep while the drone is armed: disarm first.",
                        "MobileAlpha: OVERWATCH refused - No sleep while the drone is armed: disarm first.",
                        "MobileAlpha: DEEP SLEEP refused - No sleep while the drone is armed: disarm first."), log);
            } finally {
                close(main.window);
            }
        });
    }

    // ------------------------------------------------------------------ FLEET's rows

    /** FLEET hands on the control pressed - its mode's button, or EVERY - for a refusal to be said there. */
    @Test
    void fleetsButtonsHandOnTheControlPressed() throws Exception {
        onEdt(() -> {
            Theme.install();
            List<JComponent> at = new ArrayList<>();
            List<Integer> modes = new ArrayList<>();
            FleetManagementPanel p = new FleetManagementPanel(new Quiet() {
                @Override
                public void mode(String phone, int mode, int intervalMin) {
                    fail("the old way, with no control: " + mode);
                }

                @Override
                public void mode(String phone, int mode, int intervalMin, JComponent pressed) {
                    modes.add(mode);
                    at.add(pressed);
                }
            });
            p.setCards(List.of(card(PHONE, "CONNECTED", null)));
            AbstractButton standby = find(p, "STANDBY"), watch = find(p, "OVERWATCH"), sleep = find(p, "DEEP SLEEP");
            standby.doClick();
            watch.doClick();
            sleep.doClick();
            assertEquals(List.of(ControlLink.POWER_STANDBY, ControlLink.POWER_OVERWATCH, ControlLink.POWER_DEEP_SLEEP), modes);
            assertEquals(List.of(standby, watch, sleep), at, "each its own button");
            // EVERY on a sleeping phone asks its sleep again with the new check-in: said at EVERY
            p.setCards(List.of(card(ELSEWHERE, "ASLEEP", null)));
            JComboBox<?> every = combo(p);
            every.setSelectedIndex(every.getSelectedIndex() == 1 ? 2 : 1);
            assertEquals(ControlLink.POWER_DEEP_SLEEP, modes.get(3));
            assertSame(every, at.get(3), "EVERY, the control changed");
        });
    }

    /**
     * The lab's presses on FLEET's row of the drone flown here, armed: STANDBY, DEEP SLEEP, OVERWATCH - each refused at
     * its own button, in the map window (as MainWindow.fleetRequest: STANDBY's own refusal, DEEP SLEEP's and OVERWATCH's
     * askPower's). Nothing in the main window, the LINK card's buttons still.
     */
    @Test
    void fleetOnTheDroneFlownHereIsSaidInTheMapWindow() throws Exception {
        onEdt(() -> {
            Theme.install();
            Main main = new Main();
            List<String> log = new ArrayList<>();
            MapSide map = new MapSide(new Quiet() {
                @Override
                public void mode(String phone, int mode, int intervalMin, JComponent pressed) {
                    String[] no = MainWindow.powerRefusal(mode, -1, phone, true, false, false, true, true);
                    MainWindow.sayRefused(pressed, main.video, phone, PowerController.modeWord(mode), no[0], no[1], log::add);
                }
            }, true, card(PHONE, "CONNECTED", null));
            try {
                for (String word : List.of("STANDBY", "DEEP SLEEP", "OVERWATCH")) {
                    AbstractButton b = map.button(word);
                    b.doClick();
                    assertSaidAt(map.window, (JComponent) b, null, "ARMED");
                    assertTrue(NotPossible.shaking((JComponent) b), "FLEET's " + word + " shakes");
                    assertEquals(List.of(), LabNoticeAccess.notices(main.window), word + ": nothing in the main window");
                    assertFalse(NotPossible.shaking(main.overwatch) || NotPossible.shaking(main.deepSleep), word + ": the LINK card's buttons still");
                }
                assertEquals(List.of("MobileAlpha: STANDBY refused - No standby while the drone is armed: disarm first.",
                        "MobileAlpha: DEEP SLEEP refused - No sleep while the drone is armed: disarm first.",
                        "MobileAlpha: OVERWATCH refused - No sleep while the drone is armed: disarm first."), log);
            } finally {
                close(map.window, main.window);
            }
        });
    }

    /**
     * A drone armed elsewhere (FleetController.requestWhy's refusal, as MainWindow.fleetRequest says it): under the button
     * pressed - it went under the whole FLEET panel - and EVERY's under EVERY.
     */
    @Test
    void aDroneArmedElsewhereIsRefusedAtTheButtonNotThePanel() throws Exception {
        onEdt(() -> {
            Theme.install();
            Main main = new Main();
            List<String> log = new ArrayList<>();
            MapSide map = new MapSide(new Quiet() {
                @Override
                public void mode(String phone, int mode, int intervalMin, JComponent pressed) {
                    String no = FleetManager.refusal(phone, true, false, false, false, -1);
                    MainWindow.sayRefused(pressed, main.video, phone, PowerController.modeWord(mode), "NOT NOW", no, log::add);
                }
            }, true, card(ELSEWHERE, "ACTIVE", null));
            try {
                AbstractButton watch = map.button("OVERWATCH");
                watch.doClick();
                LockedNotice n = assertSaidAt(map.window, (JComponent) watch, null, "NOT NOW");
                assertNotSame(map.fleet, n.anchor(), "not the whole panel");
                assertTrue(NotPossible.shaking((JComponent) watch));
                // EVERY of a sleeping one, still armed (its phone said so): said at EVERY
                map.fleet.setCards(List.of(card(ELSEWHERE, "ASLEEP", null)));
                map.window.validate();
                JComboBox<?> every = combo(map.fleet);
                every.setSelectedIndex(every.getSelectedIndex() == 1 ? 2 : 1);
                assertSaidAt(map.window, every, null, "NOT NOW");
                assertTrue(NotPossible.shaking(every), "EVERY shakes");
                assertEquals(List.of(), LabNoticeAccess.notices(main.window), "nothing in the main window");
                assertEquals(List.of("MobileBravo: OVERWATCH refused - Armed: land and disarm first.",
                        "MobileBravo: DEEP SLEEP refused - Armed: land and disarm first."), log);
            } finally {
                close(map.window, main.window);
            }
        });
    }

    /** FLEET's own refusals (the card's "not now", the mode it is in): at the button, and a line for the log. */
    @Test
    void fleetsOwnRefusalsGoInTheLog() throws Exception {
        onEdt(() -> {
            Theme.install();
            List<String> log = new ArrayList<>();
            MapSide map = new MapSide(new Quiet() {
                @Override
                public void refused(String phone, String word, String text) {
                    log.add(MainWindow.refusedLine(phone, word, text));
                }
            }, true, card(ELSEWHERE, "ACTIVE", "HOLDING"));
            try {
                AbstractButton watch = map.button("OVERWATCH");
                watch.doClick();
                assertSaidAt(map.window, (JComponent) watch, null, "NOT NOW");
                assertTrue(NotPossible.shaking((JComponent) watch));
                map.fleet.setCards(List.of(card(ELSEWHERE, "STANDBY", null)));
                AbstractButton standby = map.button("STANDBY");
                standby.doClick();
                assertSaidAt(map.window, (JComponent) standby, null, "ALREADY STANDBY");
                assertEquals(List.of("MobileBravo: OVERWATCH refused - HOLDING", "MobileBravo: STANDBY refused - MobileBravo is in STANDBY already."), log);
            } finally {
                close(map.window);
            }
        });
    }

    /**
     * F-199 (2026-11-26, the pilot's SITL session): DEEP SLEEP pressed again before the card showed the phone had taken it
     * was queued again; the third press said ALREADY but left that one queued (taken a minute later). ALREADY drops the
     * same mode queued meanwhile.
     */
    @Test
    void alreadyDropsTheSameModeQueuedMeanwhile() throws Exception {
        onEdt(() -> {
            Theme.install();
            List<String> cancelled = new ArrayList<>();
            List<String> log = new ArrayList<>();
            MapSide map = new MapSide(new Quiet() {
                @Override
                public void cancel(String phone) {
                    cancelled.add(phone);
                }

                @Override
                public void refused(String phone, String word, String text) {
                    log.add(MainWindow.refusedLine(phone, word, text));
                }
            }, true, card(ELSEWHERE, "ASLEEP", null, "DEEP SLEEP"));
            try {
                AbstractButton deep = map.button("DEEP SLEEP");
                deep.doClick();
                assertSaidAt(map.window, (JComponent) deep, null, "ALREADY DEEP SLEEP");
                assertEquals(List.of(ELSEWHERE), cancelled, "the one queued again dropped");
                assertEquals(List.of("MobileBravo: DEEP SLEEP refused - MobileBravo is in DEEP SLEEP already."), log);
            } finally {
                close(map.window);
            }
        });
    }

    // ------------------------------------------------------------------ the windows

    /** A window whose parts count as on screen: displayable, never put on the screen (TourTest's controls do the same). */
    private static final class Shown extends JFrame {
        Shown(String title) {
            super(title);
        }

        @Override
        public boolean isShowing() {
            return isDisplayable();
        }
    }

    /** The main window as the lab had it (1936 x 1048): the LINK card's DEEP SLEEP and OVERWATCH side by side, the video right of the card. */
    private static final class Main {
        final Shown window = new Shown("DRAUPNE Link dev");
        final JButton deepSleep = Theme.secondaryButton("Deep sleep"), overwatch = Theme.secondaryButton("Overwatch");
        final JPanel video = new JPanel();

        Main() {
            JPanel content = new JPanel(null);
            JPanel row = new JPanel(new GridLayout(1, 0, 6, 0));
            row.add(deepSleep);
            row.add(overwatch);
            row.setBounds(40, 224, 424, 34);
            content.add(row);
            video.setBounds(496, 120, 1380, 776);
            content.add(video);
            window.setContentPane(content);
            window.setSize(1936, 1048);
            window.addNotify();
            window.validate();
        }
    }

    /** The map window (1936 x 1048): the map, FLEET out at its right edge, the bottom bar under them - or none (no room under FLEET's buttons). */
    private static final class MapSide {
        final Shown window = new Shown("DRAUPNE Link map");
        final FleetManagementPanel fleet;

        MapSide(FleetManagementPanel.Actions actions, boolean bottomBar, FleetCards.Card card) {
            fleet = new FleetManagementPanel(actions);
            JPanel content = new JPanel(new BorderLayout(0, 12));
            content.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
            content.add(new JPanel(), BorderLayout.CENTER);
            content.add(fleet, BorderLayout.EAST);
            if (bottomBar) {
                JPanel bar = new JPanel();
                bar.setPreferredSize(new Dimension(10, 70));
                content.add(bar, BorderLayout.SOUTH);
            }
            window.setContentPane(content);
            fleet.setCards(List.of(card));
            fleet.setOpen(true, false);
            window.setSize(1936, 1048);
            window.addNotify();
            window.validate();
        }

        AbstractButton button(String text) {
            AbstractButton b = find(fleet, text);
            assertNotNull(b, text);
            return b;
        }
    }

    /** FLEET's actions that ask nothing. */
    private abstract static class Quiet implements FleetManagementPanel.Actions {
        @Override
        public void mode(String phone, int mode, int intervalMin) {
        }

        @Override
        public void clips(String phone) {
        }

        @Override
        public void cancel(String phone) {
        }
    }

    /**
     * The notice up in this window points at the control pressed, says this title, and is under it or over it (its tip
     * at it), never over avoid; it is returned.
     */
    private static LockedNotice assertSaidAt(JFrame w, JComponent pressed, Component avoid, String title) {
        LockedNotice n = null;
        for (LockedNotice k : notices(w)) if (k.anchor() == pressed) n = k;
        assertNotNull(n, "words at " + named(pressed) + " in " + w.getTitle() + ": " + LabNoticeAccess.notices(w));
        boolean titled = false;
        for (LabNoticeAccess.Notice said : LabNoticeAccess.notices(w)) titled |= said.title().equals(title);
        assertTrue(titled, "says " + title + ": " + LabNoticeAccess.notices(w));
        Component layer = w.getLayeredPane();
        Rectangle b = SwingUtilities.convertRectangle(pressed.getParent(), pressed.getBounds(), layer);
        assertTrue(n.over() ? n.getY() + n.getHeight() <= b.y : n.getY() >= b.y + b.height, "by " + named(pressed) + ": " + n.getBounds() + ", it " + b);
        assertTrue(n.getX() <= b.x + b.width / 2 && n.getX() + n.getWidth() >= b.x + b.width / 2, "its tip at " + named(pressed) + ": " + n.getBounds());
        if (avoid != null) {
            Rectangle v = SwingUtilities.convertRectangle(avoid.getParent(), avoid.getBounds(), layer);
            assertFalse(n.getBounds().intersects(v), "never over the video: " + n.getBounds());
        }
        return n;
    }

    private static String named(JComponent c) {
        return c instanceof AbstractButton b ? b.getText() : c.getClass().getSimpleName();
    }

    /** The notices up in this window. */
    private static List<LockedNotice> notices(JFrame w) {
        List<LockedNotice> out = new ArrayList<>();
        for (Component c : w.getLayeredPane().getComponents()) if (c instanceof LockedNotice n && n.isVisible()) out.add(n);
        return out;
    }

    private static void close(JFrame... windows) {
        for (JFrame w : windows) {
            for (LockedNotice n : notices(w)) n.dismiss();
            w.dispose();
        }
    }

    private static FleetCards.Card card(String name, String badge, String note) {
        return card(name, badge, note, null);
    }

    /** As above, a mode queued for it (FleetManager.modeName's word; null: none). */
    private static FleetCards.Card card(String name, String badge, String note, String queued) {
        MapView.Kind k = switch (badge) {
            case "STANDBY" -> MapView.Kind.STANDBY;
            case "ASLEEP" -> MapView.Kind.ASLEEP;
            case "OVERWATCH" -> MapView.Kind.OVERWATCH;
            default -> MapView.Kind.ACTIVE;
        };
        return new FleetCards.Card(name, false, k, badge, 3.8, 0, 60, false, -1, 5, 2_000, 3, 1, 9, 0, 0,
                FleetCards.NO_TEMP, FleetCards.NO_TEMP, queued, note, -1);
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

    private static JComboBox<?> combo(Container c) {
        for (Component k : c.getComponents()) {
            if (k instanceof JComboBox<?> box) return box;
            if (k instanceof Container inner) {
                JComboBox<?> f = combo(inner);
                if (f != null) return f;
            }
        }
        return null;
    }

    private interface Body {
        void run() throws Exception;
    }

    /** On the Swing thread, its failure thrown here. */
    private static void onEdt(Body body) throws Exception {
        Throwable[] failed = {null};
        SwingUtilities.invokeAndWait(() -> {
            try {
                body.run();
            } catch (Throwable t) {
                failed[0] = t;
            }
        });
        if (failed[0] instanceof Error e) throw e;
        if (failed[0] instanceof Exception e) throw e;
    }
}
