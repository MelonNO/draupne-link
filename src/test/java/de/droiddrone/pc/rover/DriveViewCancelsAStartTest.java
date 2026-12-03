package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (G1): View's tap cancels a self-driving action - also one still on its way (GO HERE arming the rover, its
 * place asked and GUIDED not shown yet): the port says a start is under way, the tap sends HOLD (the window's STOP, which
 * ends the start). With nothing under way and no self-driving mode it still does nothing (round 4).
 */
class DriveViewCancelsAStartTest {
    private long now = 1000;

    static final class Port implements RoverLinkPort {
        int stops;
        int mode = RoverRules.MODE_HOLD;
        boolean starting;

        public boolean send(byte packetId, byte[] payload) {
            return true;
        }

        public boolean stop() {
            stops++;
            return true;
        }

        public boolean go() {
            return true;
        }

        public int mode() {
            return mode;
        }

        public boolean isGroundVehicle() {
            return true;
        }

        @Override
        public boolean selfDrivingStarting() {
            return starting;
        }
    }

    private static PadReading pad(boolean viewTap) {
        return new PadReading(1500, 1500, true, 0, 0, 0, Set.of(), false, false, 0, viewTap, viewTap, 0, true);
    }

    private void tap(DriveInput d) {
        now += 20;
        d.tick(pad(true));
        now += 20;
        d.tick(pad(false));
    }

    @Test
    void viewTapCancelsAStartOnItsWay() {
        Port p = new Port();
        DriveInput d = new DriveInput(p, DriveInput.Layout.DEFAULT, () -> now);
        d.tick(pad(false));
        tap(d);
        assertEquals(0, p.stops, "nothing under way, HOLD: a tap does nothing");
        p.starting = true; // GO HERE arming the rover, its place on the way
        tap(d);
        assertEquals(1, p.stops, "the tap cancels it");
        p.starting = false;
        p.mode = RoverRules.MODE_GUIDED; // as before: a self-driving mode
        tap(d);
        assertEquals(2, p.stops);
    }
}
