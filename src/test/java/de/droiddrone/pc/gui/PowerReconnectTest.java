package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5 (the pilot's window, 2 Dec 22:29:39: reconnected to RoverYankee, and at "Settings accepted" the log said
 * "The drone doesn't answer the power mode: its app is older than 2.3.0-pc.21"): not a version check - the
 * OVERWATCH asked 11 s earlier on the link before had left its first send's time, and the new link's first refresh,
 * before any PHONE_POWER on it, counted from there. A drone's app sends its power record with its first telemetry and
 * hid it; a rover's Pi answers only when asked. A new link counts from its own first send.
 */
class PowerReconnectTest {
    private final PowerController power = new PowerController(new PowerController.Host() {
        @Override public String nameAt(String ip) { return null; }
        @Override public boolean observed(String name) { return false; }
        @Override public void observedCheckIn(String ip, String name) { }
        @Override public void logLater(String line) { }
        @Override public void saveAsleep(String saved) { }
    }, System::currentTimeMillis);

    @Test
    void aNewLinkIsNotCalledTooOldFromTheLastLinksAsk() {
        long t = 1_000_000;
        // the last link: OVERWATCH asked and sent (its answer came on that link)
        power.wanted = ControlLink.POWER_OVERWATCH;
        power.askedAt = t;
        power.notSent();
        power.sent(t);
        // DISCONNECT, then CONNECT 11 s on: NORMAL is asked of the new link, nothing heard on it yet
        power.linkStarted();
        assertEquals(ControlLink.POWER_NORMAL, power.wanted);
        assertFalse(power.unanswered(t + 11_000, false), "not old at the new link's first moment");
        power.sent(t + 11_000);
        assertFalse(power.unanswered(t + 20_000, false));
        // an app that truly never answers is still told, 10 s after this link's first send
        assertTrue(power.unanswered(t + 21_500, false));
        assertFalse(power.unanswered(t + 21_500, true), "answered: never");
        assertTrue(List.of(power.phoneAsleep, power.awaitingWake).stream().noneMatch(b -> b));
    }
}
