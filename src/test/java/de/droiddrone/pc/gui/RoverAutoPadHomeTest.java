package de.droiddrone.pc.gui;

import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.rover.auto.AutoCheck;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 3, HOME from the pad menu: offered only while armed; its approval on the OSD (where to, distance, speed,
 * diffs and gear, or why not); only A held 1 s starts it, judged again then; B cancels; 15 s idle closes; disarmed
 * meanwhile closes ("arm first"); a refusal is said on the OSD in plain words. The rover made up; the clock the test's.
 */
class RoverAutoPadHomeTest {
    private long now = 100_000;
    private final RoverAutoGoHereTest.Port port = new RoverAutoGoHereTest.Port();
    private RoverAutoUi ui;

    private RoverAutoPadHome home() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ui = new RoverAutoUi(null, port, () -> now);
            ui.showBoxes = false;
        });
        return ui.padHome();
    }

    private void tick(long ms) {
        now += ms;
        port.state = RoverAutoGoHereTest.Port.ready(); // the rover talks: a fresh state
        ui.tick();
    }

    @Test
    void onlyAHeldASecondStartsItAndOnlyArmed() throws Exception {
        RoverAutoPadHome h = home();
        assertEquals("HOME", h.itemWord());
        assertTrue(h.itemEnabled());
        assertTrue(h.openApproval());
        assertTrue(h.isOpen());
        RoverAutoOsd.Approval a = ui.osdApproval();
        assertEquals("HOME: RoverAlpha", a.title());
        assertEquals("WHERE IT WAS ARMED", a.rows().get(0)[1]);
        assertEquals("111 m", a.rows().get(1)[1]);
        assertEquals("up to 4.5 km/h", a.rows().get(2)[1]);
        assertEquals("FRONT DIFF OPEN, REAR DIFF OPEN, GEAR HIGH", a.rows().get(3)[1]);
        assertNull(a.refusal());
        assertTrue(port.sent.isEmpty(), "the approval sends nothing");
        h.a(true);
        tick(500);
        assertEquals(0.5, ui.osdApproval().hold(), 1e-9, "the bar half full");
        tick(400);
        assertTrue(port.sent.isEmpty(), "0.9 s: not yet");
        h.a(false); // let go early: nothing
        tick(400);
        assertTrue(port.sent.isEmpty());
        assertEquals(0, ui.osdApproval().hold(), 1e-9);
        h.a(true);
        tick(1000);
        assertEquals(1, port.sent.size(), "held 1 s: HOME");
        assertEquals(RoverRules.MODE_RTL, FcCommand.read(port.sent.get(0), port.sent.get(0).length).mode);
        assertFalse(h.isOpen());
        assertNull(ui.osdApproval());
        assertEquals("HOME: ASKED", ui.words());
        assertEquals("HOME: ASKED", ui.osdLines().get(0).text(), "what it does, on the OSD");
    }

    @Test
    void bCancelsAndIdleClosesNothingSent() throws Exception {
        RoverAutoPadHome h = home();
        assertTrue(h.openApproval());
        h.a(true);
        tick(600);
        h.b();
        assertFalse(h.isOpen());
        tick(2000);
        assertTrue(port.sent.isEmpty());
        assertTrue(h.openApproval());
        tick(RoverAutoPadHome.IDLE_MS + 100);
        assertFalse(h.isOpen(), "15 s without a press");
        assertTrue(port.sent.isEmpty());
    }

    @Test
    void theWaysHomeAndTheTrack() throws Exception {
        RoverAutoPadHome h = home();
        assertTrue(h.openApproval());
        h.change(+1); // no home point set: skipped
        assertEquals("THE WAY IT CAME", h.wayWord());
        h.change(+1);
        assertEquals("WHERE IT WAS ARMED", h.wayWord());
        ui.auto().setHomePoint(59.902, 10.701);
        h.change(+1);
        assertEquals("MY HOME POINT", h.wayWord());
        h.change(+1);
        assertEquals("THE WAY IT CAME", h.wayWord());
        h.a(true);
        tick(1000);
        assertEquals(RoverRules.MODE_SMART_RTL, FcCommand.read(port.sent.get(0), port.sent.get(0).length).mode);
    }

    @Test
    void disarmedNothingIsOfferedAndDisarmedMeanwhileCloses() throws Exception {
        RoverAutoPadHome h = home();
        port.armed = false;
        assertFalse(h.itemEnabled());
        assertEquals("arm first", h.itemWhyNot());
        assertFalse(h.openApproval());
        assertFalse(h.isOpen());
        assertEquals(AutoCheck.ARM_FIRST, ui.osdLines().get(0).text(), "said on the OSD");
        assertTrue(ui.osdLines().get(0).warn());
        port.armed = true;
        assertTrue(h.openApproval());
        h.a(true);
        port.armed = false; // disarmed while A is held
        tick(1000);
        assertFalse(h.isOpen());
        assertTrue(port.sent.isEmpty());
        now += RoverAutoOsd.SAY_MS + 1;
        assertTrue(ui.osdLines().isEmpty(), "the note goes after 4 s");
    }

    @Test
    void aRefusalIsSaidOnTheOsdInPlainWords() throws Exception {
        RoverAutoPadHome h = home();
        assertTrue(h.openApproval());
        port.state = RoverAutoGoHereTest.Port.ready();
        port.state.aux[RoverWire.REAR_DIFF] = RoverWire.POS_BETWEEN;
        ui.tick(); // the approval says why
        assertEquals("Rear diff still moving: not at an end", ui.osdApproval().refusal());
        h.a(true);
        now += 1000;
        ui.tick(); // the state still says the diff moves: judged again at the hold - refused, nothing sent
        assertTrue(port.sent.isEmpty());
        assertEquals("HOME: Rear diff still moving: not at an end", ui.osdLines().get(0).text());
    }
}
