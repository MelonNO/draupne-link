package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverBootWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.util.List;

import static de.droiddrone.pc.gui.RoverTabTest.click;
import static de.droiddrone.pc.gui.RoverTabTest.detail;
import static de.droiddrone.pc.gui.RoverTabTest.row;
import static de.droiddrone.pc.gui.RoverTabTest.titles;
import static de.droiddrone.pc.gui.RoverTabTest.withBoot;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (the pilot, 3 Dec 16:50: "add a setting in under the rover menu that reveres the steering direction"): ROVER >
 * BOOT's switch row STEERING REVERSED. It shows what the rover's Pixhawk says (never a guess: "Asking the rover ..." until
 * known), is greyed with its reason while there is no rover, it is armed, this PC is not its pilot, the Pi is older, the
 * Pixhawk has no steering output or another BOOT request runs; switching it asks the rover's Pi once (ROVER_SET 178),
 * and the answer comes on the row. Made and laid out, never shown.
 */
class RoverBootSteeringRowTest {
    static final String ROW = "STEERING REVERSED", HINT = "Stick right steers left? Switch this.";
    final RoverTabTest t = new RoverTabTest();

    @AfterEach
    void stop() {
        t.stop();
    }

    static RoverBootWire.Boot steering(int count, int running, int result, int steering) {
        return new RoverBootWire.Boot(count, running, 0, 0, 0, 0, "", result, steering, 1);
    }

    static final RoverBootWire.Boot NORMAL = steering(0, 0, 0, RoverBootWire.STEERING_NORMAL),
            REVERSED = steering(0, 0, 0, RoverBootWire.STEERING_REVERSED);

    /** BOOT's page with the rover in this state; the test runs on the window's thread. */
    void page(RoverWire.State s, RoverAutoUi auto, java.util.function.Consumer<JPopupMenu> test) throws Exception {
        if (s != null) {
            t.d = t.rover();
            t.d.drive().onRoverState(s);
        }
        t.menu(auto);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = t.menu.menu();
            t.menu.open(RoverMenu.BOOT);
            test.accept(m);
        });
    }

    static MenuRows.SwitchRow sw(JPopupMenu m) {
        return (MenuRows.SwitchRow) row(m, ROW);
    }

    long asked() {
        return t.sent.stream().filter(x -> x.item == RoverBootWire.SET_STEERING_REVERSED).count();
    }

    @Test
    void underBoot_aSwitchRow_last() throws Exception {
        page(withBoot(false, NORMAL), null, m -> {
            assertEquals(List.of("BOOT", "LEVEL", "NOSE POINTS TO", "QUICK", "COMPASS", ROW), titles(m));
            assertSame(MenuRows.SwitchRow.class, row(m, ROW).getClass(), "TOOLS's switch row");
        });
    }

    @Test
    void showsThePixhawksWord() throws Exception {
        page(withBoot(false, NORMAL), null, m -> {
            assertTrue(sw(m).isEnabled());
            assertFalse(sw(m).isOn(), "the Pixhawk says normal");
            assertEquals(HINT, detail(sw(m)));
        });
        t.stop();
        page(withBoot(false, REVERSED), null, m -> {
            assertTrue(sw(m).isEnabled());
            assertTrue(sw(m).isOn(), "the Pixhawk says reversed");
        });
    }

    @Test
    void notKnownYet_asking_greyed() throws Exception {
        page(withBoot(false, steering(0, 0, 0, RoverBootWire.STEERING_ASKING)), null, m -> {
            assertFalse(sw(m).isEnabled(), "no guess to switch from");
            assertEquals("Asking the rover ...", detail(sw(m)));
            click(m, ROW);
        });
        assertEquals(0, asked());
    }

    @Test
    void greyedWithItsReason_nothingAsked() throws Exception {
        page(null, null, m -> {
            assertFalse(sw(m).isEnabled());
            assertEquals("No rover connected", detail(sw(m)));
            click(m, ROW);
        });
        t.stop();
        page(withBoot(true, REVERSED), null, m -> {
            assertFalse(sw(m).isEnabled());
            assertEquals("Only while disarmed", detail(sw(m)));
            assertTrue(sw(m).isOn(), "still the Pixhawk's word");
            click(m, ROW);
        });
        t.stop();
        page(withBoot(false, new RoverBootWire.Boot(0, 0, 0, 0, 0, 0, "")), null, m -> { // a round-9 Pi
            assertFalse(sw(m).isEnabled());
            assertEquals("Not on this rover's Pi", detail(sw(m)));
            click(m, ROW);
        });
        t.stop();
        page(withBoot(false, steering(0, 0, 0, RoverBootWire.STEERING_NONE)), null, m -> {
            assertFalse(sw(m).isEnabled());
            assertEquals("No steering output on the Pixhawk", detail(sw(m)));
            click(m, ROW);
        });
        t.stop();
        page(withBoot(false, steering(1, RoverBootWire.JOB_LEVEL, 0, RoverBootWire.STEERING_NORMAL)), null, m -> {
            assertFalse(sw(m).isEnabled());
            assertEquals("Wait: levelling first", detail(sw(m)));
            click(m, ROW);
        });
        t.stop();
        page(withBoot(false, steering(1, RoverBootWire.JOB_COMPASS, 0, RoverBootWire.STEERING_NORMAL)), null, m -> {
            assertFalse(sw(m).isEnabled());
            assertEquals("Wait: the compass first", detail(sw(m)));
            click(m, ROW);
        });
        assertEquals(0, asked(), "nothing asked " + t.sent);
    }

    @Test
    void notThisPcsRover_greyed_nothingAsked() throws Exception {
        RoverAutoGoHereTest.Port port = new RoverAutoGoHereTest.Port();
        port.pilot = false; // a watcher's or spectator's window
        RoverAutoUi[] u = {null};
        SwingUtilities.invokeAndWait(() -> u[0] = new RoverAutoUi(null, port));
        page(withBoot(false, NORMAL), u[0], m -> {
            assertFalse(sw(m).isEnabled());
            assertEquals("Only from the PC in control", detail(sw(m)));
            click(m, ROW);
        });
        assertEquals(0, asked());
    }

    @Test
    void switched_asksOnce_thenTheRoversAnswer() throws Exception {
        page(withBoot(false, NORMAL), null, m -> {
            click(m, ROW);
            assertEquals(RoverMenu.BOOT, t.menu.page(), "the menu stays open: the answer comes on this row");
            assertTrue(sw(m).isOn(), "the switch where he put it");
            assertFalse(sw(m).isEnabled(), "asking: no second press");
            assertEquals("Asking the rover ...", detail(sw(m)));
            click(m, ROW);
            t.menu.followNow();
            assertTrue(sw(m).isOn(), "still where he put it while asking");
        });
        t.poll(1); // what the rover's link had in flight before gives up (no rover answers here): the steering's goes
        assertEquals(1, asked(), "asked once " + t.sent);
        assertEquals(1, t.sent.get(t.sent.size() - 1).value, "1: reversed");
        // the Pi took it (WORKING) and runs it
        RoverWire.State working = withBoot(false, steering(1, RoverBootWire.JOB_STEERING, 0, RoverBootWire.STEERING_NORMAL));
        working.lastSetSeq = t.sent.get(t.sent.size() - 1).seq;
        working.lastSetResult = RoverWire.RESULT_WORKING;
        t.d.drive().onRoverState(working);
        SwingUtilities.invokeAndWait(() -> {
            t.menu.followNow();
            JPopupMenu m = t.menu.menu();
            t.menu.open(RoverMenu.BOOT);
            assertFalse(sw(m).isEnabled());
            assertEquals("Asking the rover ...", detail(sw(m)));
            assertFalse(row(m, "LEVEL").isEnabled(), "LEVEL waits for it");
            assertFalse(row(m, "COMPASS").isEnabled(), "COMPASS waits for it");
        });
        // done: the Pixhawk says reversed
        t.d.drive().onRoverState(withBoot(false, steering(1, 0, RoverBootWire.RESULT_DONE, RoverBootWire.STEERING_REVERSED)));
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = t.menu.menu();
            t.menu.open(RoverMenu.BOOT);
            assertTrue(sw(m).isEnabled());
            assertTrue(sw(m).isOn());
            assertEquals("STEERING REVERSED", detail(sw(m)));
            click(m, ROW); // and back
            assertFalse(sw(m).isOn(), "the switch where he put it");
            assertEquals("Asking the rover ...", detail(sw(m)));
        });
        t.poll(3); // the first request's WORKING runs out (RoverSets: 5 s), the second goes
        assertEquals(2, asked());
        assertEquals(0, t.sent.get(t.sent.size() - 1).value, "0: normal");
        t.d.drive().onRoverState(withBoot(false, steering(2, 0, RoverBootWire.RESULT_DONE, RoverBootWire.STEERING_NORMAL)));
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = t.menu.menu();
            t.menu.open(RoverMenu.BOOT);
            assertFalse(sw(m).isOn());
            assertEquals("STEERING NORMAL", detail(sw(m)));
        });
    }

    @Test
    void whileLevelIsAsked_greyed_nothingAsked() throws Exception {
        page(withBoot(false, NORMAL), null, m -> {
            RoverTabTest.choose(m, "LEVEL", 0);
            assertFalse(sw(m).isEnabled(), "one BOOT request at a time");
            assertEquals("Asking the rover ...", detail(sw(m)));
            click(m, ROW);
            assertFalse(sw(m).isOn(), "the Pixhawk's word");
        });
        t.poll(2);
        assertEquals(0, asked(), "nothing asked " + t.sent);
    }

    @Test
    void aRefusalShowsThePixhawksWordAgain() throws Exception {
        RoverBootWire.Boot refused = new RoverBootWire.Boot(1, 0, 0, 0, 0, 0, "the Pixhawk kept 0", RoverBootWire.RESULT_NOT_TAKEN,
                RoverBootWire.STEERING_NORMAL, 1);
        page(withBoot(false, refused), null, m -> {
            assertFalse(sw(m).isOn(), "the Pixhawk's word: normal");
            assertEquals("Not taken: the Pixhawk kept 0", detail(sw(m)));
        });
    }

    @Test
    void words() {
        assertEquals(HINT, RoverMenu.steeringWords(NORMAL));
        assertEquals("STEERING REVERSED", RoverMenu.steeringWords(steering(1, 0, RoverBootWire.RESULT_DONE, RoverBootWire.STEERING_REVERSED)));
        assertEquals("STEERING NORMAL", RoverMenu.steeringWords(steering(1, 0, RoverBootWire.RESULT_DONE, RoverBootWire.STEERING_NORMAL)));
        assertEquals("Refused: armed", RoverMenu.steeringWords(steering(1, 0, RoverBootWire.RESULT_REFUSED_ARMED, RoverBootWire.STEERING_NORMAL)));
        assertEquals("Refused: no Pixhawk", RoverMenu.steeringWords(steering(1, 0, RoverBootWire.RESULT_NO_FC, RoverBootWire.STEERING_NORMAL)));
        assertEquals("No answer from the Pixhawk", RoverMenu.steeringWords(steering(1, 0, RoverBootWire.RESULT_TIMEOUT, RoverBootWire.STEERING_NORMAL)));
        assertEquals("FAILED: Steering on outputs 1 and 4", RoverMenu.steeringWords(new RoverBootWire.Boot(1, 0, 0, 0, 0, 0,
                "Steering on outputs 1 and 4", RoverBootWire.RESULT_FAILED, RoverBootWire.STEERING_NORMAL, 1)));
    }
}
