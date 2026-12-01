package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-85, the pilot: "say" - "Read them always: CALL RESERVE works, DISCARD says why not"): the radio's DISCARD
 * LEAD and CALL RESERVE with no drone connected. Before, only a connected drone's session read them - with none a press
 * did nothing and nothing was said. Now the window's joystick listener between links reads them.
 */
class IdleFleetSwitchesTest {
    private final RcMapper twelve = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4", "axis5", "axis6",
            "axis7", "axis8", "axis9", "axis10", "axis11"});
    private final long[] now = {1_000_000};
    private final List<Integer> events = new ArrayList<>();

    /** AUX5 (frame 8) DISCARD LEAD, AUX6 (frame 9) CALL RESERVE, each -1 (down) or 1 (up). */
    private static Joystick.State radio(float discard, float reserve) {
        float[] axes = new float[12];
        axes[3] = -1f;
        axes[8] = discard;
        axes[9] = reserve;
        return new Joystick.State(axes, new boolean[0]);
    }

    private void frames(IdleFleetSwitches s, Joystick.State state, long ms) {
        for (long t = 0; t < ms; t += 10) {
            now[0] += 10;
            s.accept(state);
        }
    }

    private static PcConfig onRadio() throws Exception {
        PcConfig c = PcConfig.defaults();
        FleetSwitches.settings(true).forEach(c::set);
        return c;
    }

    @Test
    void withNoDroneConnectedBothSwitchesAreRead() throws Exception {
        IdleFleetSwitches s = new IdleFleetSwitches(() -> twelve, onRadio(), events::add, () -> now[0]);
        frames(s, radio(-1f, -1f), 500); // resting down
        frames(s, radio(1f, -1f), 50); // DISCARD LEAD up
        assertEquals(List.of(FleetSwitches.DISCARD_LEAD), events);
        frames(s, radio(-1f, -1f), 1500);
        frames(s, radio(-1f, 1f), 100); // CALL RESERVE pressed once
        frames(s, radio(-1f, -1f), 1000);
        assertEquals(2, events.size(), events.toString());
        assertEquals(FleetSwitches.CALL_RESERVE, FleetSwitches.kind(events.get(1)));
        assertEquals(1, FleetSwitches.calls(events.get(1)));
    }

    @Test
    void aSwitchAlreadyUpNeverFiresNorANoRadioOrNoMapping() throws Exception {
        IdleFleetSwitches s = new IdleFleetSwitches(() -> twelve, onRadio(), events::add, () -> now[0]);
        frames(s, radio(1f, 1f), 2000); // up from the start: no press
        s.accept(null); // no radio
        assertEquals(List.of(), events);
        IdleFleetSwitches unmapped = new IdleFleetSwitches(() -> null, onRadio(), events::add, () -> now[0]);
        frames(unmapped, radio(-1f, -1f), 500);
        frames(unmapped, radio(1f, -1f), 50);
        assertEquals(List.of(), events, "no valid mapping: nothing read");
    }

    @Test
    void notOnTheRadioNothingIsReadUntilTheSettingsPutThemThere() throws Exception {
        PcConfig c = PcConfig.defaults();
        FleetSwitches.settings(false).forEach(c::set);
        IdleFleetSwitches s = new IdleFleetSwitches(() -> twelve, c, events::add, () -> now[0]);
        frames(s, radio(-1f, -1f), 500);
        frames(s, radio(1f, -1f), 50);
        assertEquals(List.of(), events, "the pilot hasn't put them on the radio");
        FleetSwitches.settings(true).forEach(c::set); // put on the radio while no drone is connected
        frames(s, radio(-1f, -1f), 500);
        frames(s, radio(1f, -1f), 50);
        assertEquals(List.of(FleetSwitches.DISCARD_LEAD), events, "read from the settings as they are now");
    }
}
