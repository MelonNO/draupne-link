package de.droiddrone.rover;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (the pilot: "add a setting in under the rover menu that reveres the steering direction"): ROVER > BOOT's
 * third request, ROVER_SET 178, and the steering's direction in the boot part's extra 96 - three bytes after the words,
 * so a PC of round 9 reads the state as before, and this PC reads a round-9 Pi's state as "not on this Pi".
 */
class RoverBootWireSteeringTest {
    @Test
    void theNumbersAreTheBootPartsOwn() {
        assertEquals(178, RoverBootWire.SET_STEERING_REVERSED);
        assertNotEquals(RoverBootWire.SET_LEVEL, RoverBootWire.SET_STEERING_REVERSED);
        assertNotEquals(RoverBootWire.SET_COMPASS, RoverBootWire.SET_STEERING_REVERSED);
        assertTrue(RoverBootWire.SET_STEERING_REVERSED >= 176 && RoverBootWire.SET_STEERING_REVERSED <= 191, "boot's range");
        assertEquals(96, RoverBootWire.EXTRA_ID, "the same extra");
    }

    @Test
    void theSteeringGoesRound() {
        RoverBootWire.Boot b = new RoverBootWire.Boot(5, RoverBootWire.JOB_STEERING, RoverBootWire.RESULT_DONE, 0,
                RoverBootWire.COMPASS_ON, 900, "words", RoverBootWire.RESULT_DONE, RoverBootWire.STEERING_REVERSED, 3);
        RoverBootWire.Boot r = RoverBootWire.Boot.decode(b.encode());
        assertEquals(b, r);
        assertEquals(RoverBootWire.STEERING_REVERSED, r.steering());
        assertEquals(3, r.steeringOutput());
        assertEquals(RoverBootWire.RESULT_DONE, r.steeringResult());
    }

    @Test
    void aRound9PisStateIsNotHere_andEncodedAsItWas() {
        RoverBootWire.Boot old = new RoverBootWire.Boot(2, 0, RoverBootWire.RESULT_DONE, 0, 0, 0, "ab");
        assertEquals(RoverBootWire.STEERING_NOT_HERE, old.steering());
        byte[] w = old.encode();
        assertEquals(11 + 2, w.length, "the round-9 bytes: nothing after the words");
        RoverBootWire.Boot r = RoverBootWire.Boot.decode(w);
        assertEquals(RoverBootWire.STEERING_NOT_HERE, r.steering(), "a round-9 Pi does not say it");
        assertEquals(old, r);
    }

    @Test
    void aRound9PcReadsTheNewStateAsBefore() throws IOException {
        RoverBootWire.Boot b = new RoverBootWire.Boot(7, RoverBootWire.JOB_NONE, RoverBootWire.RESULT_FAILED, RoverBootWire.RESULT_DONE,
                RoverBootWire.COMPASS_ON | RoverBootWire.CHECKED, 1800, "PreArm: x", RoverBootWire.RESULT_DONE, RoverBootWire.STEERING_NORMAL, 1);
        Object[] old = round9Decode(b.encode());
        assertNotNull(old, "round 9's reader takes it");
        assertArrayEquals(new Object[]{7, RoverBootWire.JOB_NONE, RoverBootWire.RESULT_FAILED, RoverBootWire.RESULT_DONE,
                RoverBootWire.COMPASS_ON | RoverBootWire.CHECKED, 1800, "PreArm: x"}, old);
    }

    @Test
    void everySteeringStateGoesRound() {
        for (int st : new int[]{RoverBootWire.STEERING_ASKING, RoverBootWire.STEERING_NORMAL, RoverBootWire.STEERING_REVERSED, RoverBootWire.STEERING_NONE}) {
            RoverBootWire.Boot b = new RoverBootWire.Boot(0, 0, 0, 0, 0, 0, "", RoverBootWire.RESULT_NO_STEERING, st, 0);
            assertEquals(b, RoverBootWire.Boot.decode(b.encode()), "state " + st);
        }
    }

    /** RoverBootWire.Boot.decode as round 9 wrote it (commit fc4a065a): the fields, or null. */
    private static Object[] round9Decode(byte[] d) throws IOException {
        if (d == null || d.length < 11 || d[0] != 1) return null;
        DataInputStream i = new DataInputStream(new ByteArrayInputStream(d));
        i.readByte();
        int count = i.readUnsignedShort(), running = i.readUnsignedByte(), level = i.readUnsignedByte(), compass = i.readUnsignedByte();
        int flags = i.readUnsignedShort(), heading = i.readUnsignedShort();
        int n = i.readUnsignedByte();
        byte[] s = new byte[n];
        i.readFully(s);
        return new Object[]{count, running, level, compass, flags, heading, new String(s, StandardCharsets.UTF_8)};
    }
}
