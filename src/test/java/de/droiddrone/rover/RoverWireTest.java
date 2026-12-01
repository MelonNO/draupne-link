package de.droiddrone.rover;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RoverWireTest {
    @Test
    void stateRoundTrip() {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_LOCKED | RoverWire.FLAG_FC_LINK | RoverWire.FLAG_ARMED;
        s.aux[RoverWire.FRONT_DIFF] = RoverWire.POS_ON;
        s.aux[RoverWire.REAR_DIFF] = RoverWire.POS_OFF;
        s.aux[RoverWire.GEAR] = RoverWire.POS_BETWEEN;
        s.aux[RoverWire.LIGHTS] = RoverWire.POS_UNKNOWN;
        s.gimbalYawCd = -17950;
        s.gimbalPitchCd = 2500;
        s.zoomX10 = 300;
        s.throttleLimitPct = 40;
        for (int i = 0; i < 6; i++) s.servoUs[i] = 1000 + 200 * i;
        s.lastSetSeq = 65000;
        s.lastSetResult = RoverWire.RESULT_DID_NOT_MOVE;
        s.piTempC = -5;
        s.stickAgeMs = 42;
        s.roverSw = 3;
        byte[] p = s.encode();
        RoverWire.State d = RoverWire.State.decode(p, 0, p.length);
        assertNotNull(d);
        assertEquals(s.flags, d.flags);
        assertArrayEquals(s.aux, d.aux);
        assertEquals(-17950, d.gimbalYawCd);
        assertEquals(2500, d.gimbalPitchCd);
        assertEquals(300, d.zoomX10);
        assertEquals(40, d.throttleLimitPct);
        assertArrayEquals(s.servoUs, d.servoUs);
        assertEquals(65000, d.lastSetSeq);
        assertEquals(RoverWire.RESULT_DID_NOT_MOVE, d.lastSetResult);
        assertEquals(-5, d.piTempC);
        assertEquals(42, d.stickAgeMs);
        assertEquals(3, d.roverSw);
        assertTrue(d.has(RoverWire.FLAG_LOCKED));
        assertFalse(d.has(RoverWire.FLAG_CAMERA));
    }

    @Test
    void aLongerLaterStateStillReads() {
        byte[] p = new RoverWire.State().encode();
        byte[] longer = java.util.Arrays.copyOf(p, p.length + 9);
        assertNotNull(RoverWire.State.decode(longer, 0, longer.length));
    }

    @Test
    void shortOrBrokenPayloadsAreRefused() {
        byte[] p = new RoverWire.State().encode();
        assertNull(RoverWire.State.decode(p, 0, p.length - 1));
        assertNull(RoverWire.State.decode(null, 0, 0));
        assertNull(RoverWire.Aim.decode(new byte[4], 0, 4));
        assertNull(RoverWire.Set.decode(new byte[6], 0, 6), "version 0 is not a rover packet");
        assertNull(RoverWire.Set.decode(new byte[] {1, 0, 0, 0, 0, 0}, 3, 6));
    }

    @Test
    void aimRoundTripAndClamp() {
        RoverWire.Aim a = new RoverWire.Aim();
        a.yawRate = -100;
        a.pitchRate = 250;
        a.zoomRate = 7;
        a.lookBack = true;
        byte[] p = a.encode();
        RoverWire.Aim d = RoverWire.Aim.decode(p, 0, p.length);
        assertEquals(-100, d.yawRate);
        assertEquals(100, d.pitchRate);
        assertEquals(7, d.zoomRate);
        assertFalse(d.lookForward);
        assertTrue(d.lookBack);
    }

    @Test
    void setRoundTrip() {
        byte[] p = new RoverWire.Set(0x1FFFE, RoverWire.SET_THROTTLE_LIMIT, 40).encode();
        RoverWire.Set d = RoverWire.Set.decode(p, 0, p.length);
        assertEquals(0xFFFE, d.seq);
        assertEquals(RoverWire.SET_THROTTLE_LIMIT, d.item);
        assertEquals(40, d.value);
    }

    @Test
    void theArmingRuleIsTheCentreNotTheBottom() {
        assertTrue(RoverRules.safeToArm(1500, 1500));
        assertTrue(RoverRules.safeToArm(1450, 1550));
        assertFalse(RoverRules.safeToArm(1500, 1000), "throttle low is full reverse on a rover");
        assertFalse(RoverRules.safeToArm(1500, 1551));
        assertFalse(RoverRules.safeToArm(1449, 1500));
    }

    @Test
    void theThrottleLimitScalesAroundTheCentre() {
        assertEquals(1500, RoverRules.limitThrottle(1500, 40));
        assertEquals(1700, RoverRules.limitThrottle(2000, 40));
        assertEquals(1300, RoverRules.limitThrottle(1000, 40));
        assertEquals(1500, RoverRules.limitThrottle(2000, 0));
        assertEquals(2000, RoverRules.limitThrottle(2500, 100));
        assertEquals(1000, RoverRules.limitThrottle(0, 150));
    }

    @Test
    void groundKinds() {
        assertTrue(RoverRules.isGround(10));
        assertTrue(RoverRules.isGround(11));
        assertFalse(RoverRules.isGround(2));
    }
}
