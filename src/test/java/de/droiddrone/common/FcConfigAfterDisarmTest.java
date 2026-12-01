package de.droiddrone.common;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-195 (2026-11-26, the SITL lab): after a landing the PC showed ARMED about 6 s longer. A port settings change queued at
 * a take-over in the air (made only on a disarmed FC) was made the instant the phone's timer saw the disarm: the FC's
 * port restarted before the telemetry record that says DISARMED had gone to the PC, the record went with the port's
 * queue, and the next waits for the FC's parameters to be read again. Now DISARMED goes to the PC first.
 */
class FcConfigAfterDisarmTest {
    static final long T = 1_975_000;

    /** The order: deferred in the air, the disarm seen, held until a DISARMED record went out, then made - once. */
    @Test
    void theDisarmedWordGoesOutBeforeThePortRestarts() {
        FcConfigAfterDisarm g = new FcConfigAfterDisarm();
        g.statusSent(false); // in the air: ARMED records going out
        assertTrue(g.defer(), "taken over in the air: it waits (said once)");
        assertFalse(g.defer(), "asked again: already waiting");
        for (long t = T - 10_000; t < T; t += 1000) assertFalse(g.applyNow(false, t), "armed: never");
        // the heartbeat that says DISARMED: the guards know at once, the timer's tick may come before the record is sent
        assertFalse(g.applyNow(true, T), "disarmed, but the PC hasn't been told: not yet");
        assertFalse(g.applyNow(true, T + 10), "still not told");
        g.statusSent(true); // the telemetry sender sent the mode record with armed 0
        assertTrue(g.applyNow(true, T + 1000), "told: the change is made now");
        assertFalse(g.waiting());
        assertFalse(g.applyNow(true, T + 2000), "once");
    }

    /** No DISARMED record going out (no PC, the FC's parameters not read): made 3 s after the disarm all the same. */
    @Test
    void withNoWordItIsMadeAfterTheFallback() {
        FcConfigAfterDisarm g = new FcConfigAfterDisarm();
        g.defer();
        assertFalse(g.applyNow(true, T));
        assertFalse(g.applyNow(true, T + FcConfigAfterDisarm.FALLBACK_MS - 1));
        assertTrue(g.applyNow(true, T + FcConfigAfterDisarm.FALLBACK_MS));
    }

    /** Armed again before it was made: the wait starts over at the next disarm; an ARMED record takes the word back. */
    @Test
    void armedAgainStartsOver() {
        FcConfigAfterDisarm g = new FcConfigAfterDisarm();
        g.defer();
        assertFalse(g.applyNow(true, T));
        assertFalse(g.applyNow(false, T + 1000), "armed again");
        g.statusSent(false);
        assertFalse(g.applyNow(true, T + 5000), "disarmed again: the fallback counts from here, and the last word said ARMED");
        assertFalse(g.applyNow(true, T + 5000 + FcConfigAfterDisarm.FALLBACK_MS - 1));
        g.statusSent(true);
        assertTrue(g.applyNow(true, T + 5000 + FcConfigAfterDisarm.FALLBACK_MS - 1));
        // made at once (disarmed when it came): nothing waits
        g.defer();
        g.done();
        assertFalse(g.applyNow(true, T + 20_000));
    }

    /**
     * The phone: the timer asks every tick with the FC's state; the telemetry sender tells the gate after the datagram
     * went out; the deferred change restarts the port only after the gate says so.
     */
    @Test
    void thePhoneAsksTheGate() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        assertNotNull(root);
        Path flight = root.resolve("flight-app/overlay/Flight/src/main/java/de/droiddrone/flight");
        String udp = Files.readString(flight.resolve("Udp.java"), StandardCharsets.UTF_8).replace("\r\n", "\n");
        String service = Files.readString(flight.resolve("DDService.java"), StandardCharsets.UTF_8);
        assertTrue(service.contains("udp.applyDeferredFcConfig(armed == FcArmedState.DISARMED);"), "every tick, with the state");
        String apply = udp.substring(udp.indexOf("void applyDeferredFcConfig(boolean disarmed) {"));
        apply = apply.substring(0, apply.indexOf("\n    }"));
        assertTrue(apply.indexOf("fcConfigGate.applyNow(") > 0 && apply.indexOf("fcConfigGate.applyNow(") < apply.indexOf("serial.restart();"),
                "the gate first, then the port's restart");
        String send = udp.substring(udp.indexOf("private void sendTelemetryData(){"));
        send = send.substring(0, send.indexOf("\n    }"));
        assertTrue(send.contains("status = buf.data[4] != 0 ? 1 : 2;"), "MAVLink's mode record read for its armed flag");
        assertTrue(send.contains("buf.code == FcCommon.MSP_STATUS"), "and MSP's status");
        int out = send.indexOf("streamOut(telemetryOut.getData());\n            // F-195");
        assertTrue(out > 0 && out < send.indexOf("fcConfigGate.statusSent("), "told after the datagram went");
        assertFalse(udp.contains("fcConfigDeferred"), "no other flag");
    }
}
