package de.droiddrone.pc.gui;

import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.ArduModes;
import de.droiddrone.pc.ArduVehicle;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover work (2026-12-01): the mode bar of a ground vehicle offers MANUAL and STOP (ArduRover's HOLD) only, with
 * ArduRover's numbers; a copter's buttons send nothing to it. A copter's bar is as before.
 */
class ArduModeBarRoverTest {
    private static final FcTelemetry.Status ARDU = new FcTelemetry.Status(false, List.of("HOLD"), List.of(), 0, 0, 0, true, "HOLD");

    @Test
    void aRoverGetsManualAndStop() {
        List<byte[]> sent = new ArrayList<>();
        ArduModeBar bar = new ArduModeBar(sent::add);
        bar.update(ARDU, RoverRules.MODE_HOLD, null, 0, true, ArduVehicle.ROVER);
        assertTrue(bar.isVisible());
        assertTrue(bar.groundBar());
        assertTrue(bar.lit(ArduModeBar.Action.STOP), "HOLD lights STOP");
        assertFalse(bar.lit(ArduModeBar.Action.LOITER), "Copter's GUIDED number 4 is HOLD: no Copter button lit");
        bar.press(ArduModeBar.Action.MANUAL);
        assertEquals(RoverRules.MODE_MANUAL, FcCommand.read(sent.get(0), sent.get(0).length).mode);
        bar.press(ArduModeBar.Action.STOP);
        assertEquals(RoverRules.MODE_HOLD, FcCommand.read(sent.get(1), sent.get(1).length).mode);
        for (ArduModeBar.Action copter : new ArduModeBar.Action[]{ArduModeBar.Action.LOITER, ArduModeBar.Action.RTL,
                ArduModeBar.Action.LAND, ArduModeBar.Action.START}) {
            bar.press(copter);
        }
        assertEquals(2, sent.size(), "no Copter button sends to a rover");
    }

    @Test
    void aCopterBarIsAsBeforeAndItsRoverButtonsSendNothing() {
        List<byte[]> sent = new ArrayList<>();
        ArduModeBar bar = new ArduModeBar(sent::add);
        bar.update(ARDU, ArduModes.LOITER, null, 0); // the old call: a copter
        assertFalse(bar.groundBar());
        assertTrue(bar.lit(ArduModeBar.Action.LOITER));
        bar.press(ArduModeBar.Action.MANUAL);
        bar.press(ArduModeBar.Action.STOP);
        assertEquals(0, sent.size());
        bar.press(ArduModeBar.Action.RTL);
        assertEquals(ArduModes.RTL, FcCommand.read(sent.get(0), sent.get(0).length).mode);
    }

    @Test
    void aVehicleNotKnownGetsNoBar() {
        List<byte[]> sent = new ArrayList<>();
        ArduModeBar bar = new ArduModeBar(sent::add);
        bar.update(ARDU, 0, null, 0, true, null);
        assertFalse(bar.isVisible());
        bar.press(ArduModeBar.Action.STOP);
        bar.press(ArduModeBar.Action.LOITER);
        assertEquals(0, sent.size());
    }

    @Test
    void aRoversModeChipsAreItsOwn() {
        assertEquals(DroneIcons.AP_HOLD, DroneIcons.apCodeOf(RoverRules.MODE_HOLD, true)); // round 4: the rover pack's own HOLD form
        assertEquals(DroneIcons.AP_GUIDED, DroneIcons.apCodeOf(ArduModes.GUIDED, false), "a copter's 4 as before");
        assertEquals(DroneIcons.AP_RTL, DroneIcons.apCodeOf(RoverRules.MODE_RTL, true));
        assertEquals(DroneIcons.AP_RTL, DroneIcons.apCodeOf(RoverRules.MODE_SMART_RTL, true));
        assertEquals(DroneIcons.AP_GUIDED, DroneIcons.apCodeOf(RoverRules.MODE_GUIDED, true));
        assertEquals(DroneIcons.AP_NONE, DroneIcons.apCodeOf(RoverRules.MODE_MANUAL, true), "driven by the pilot");
        assertEquals(DroneIcons.AP_OTHER, DroneIcons.apCodeOf(RoverRules.MODE_FOLLOW, true), "Copter's RTL number is FOLLOW");
        assertEquals(DroneIcons.AP_NONE, DroneIcons.apCodeOf(-1, true));
    }

    @Test
    void theGroundMarkPaints() {
        BufferedImage img = new BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        DroneIcons.paintGroundMark(g, 20, 14, 1, DroneIcons.OK);
        g.dispose();
        boolean drawn = false;
        for (int x = 0; x < 40 && !drawn; x++) for (int y = 0; y < 40 && !drawn; y++) drawn = (img.getRGB(x, y) >>> 24) != 0;
        assertTrue(drawn, "something drawn under the sign");
    }

    @Test
    void cardsAndLastKnownTellARoverByItsName() {
        assertTrue(entry("RoverAlpha").ground());
        assertFalse(entry("MobileAlpha").ground());
    }

    private static de.droiddrone.pc.LastKnown.Entry entry(String name) {
        return new de.droiddrone.pc.LastKnown.Entry(name, Double.NaN, Double.NaN, 0, -1, Double.NaN, 0, "", 0);
    }
}
