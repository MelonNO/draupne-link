package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.PossiblyFlying;
import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.fleet.VirtualPilotPc;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * F-246 (2026-12-01, the window scenes' baseline-tools-spectator and baseline-tools-observation): a PC that watched a
 * pilot PC fly and pressed STOP WATCHING while that drone was armed was held as if a drone of its own was lost armed -
 * MainWindow.connect attached every link to this PC's "possibly flying" flag, a spectator's too, and the detach kept its
 * last word ARMED for the 10-minute lost-drone window: SLOWED on the map, IT'S DOWN - RESUME, "Downloads slowed: PCZulu
 * was lost armed 48 s ago" (PCZulu the pilot PC). Its log said "No more sticks: Betaflight fails safe." too. On
 * loopback: the virtual fleet's pilot PC flies its drone armed, this PC's links watch it as MainWindow makes them.
 */
class SpectatorHoldsNothingTest {
    private final List<String> log = new CopyOnWriteArrayList<>();
    private Fleet fleet;
    private VirtualPilotPc pilot;
    private ControlLink link;

    @AfterEach
    void tearDown() {
        if (link != null) link.close();
        if (pilot != null) pilot.close();
        if (fleet != null) fleet.close();
    }

    /** The virtual pilot PC up and flying, its drone armed. */
    private PcConfig pilotPcFlying() throws Exception {
        PcConfig config = PcConfig.defaults();
        fleet = new Fleet(config, null, log::add);
        pilot = new VirtualPilotPc(fleet, config, "PCZulu", log::add);
        pilot.fly(Fleet.DEFAULT_LAT, Fleet.DEFAULT_LON + 0.001);
        return config;
    }

    /** The link's own word reaches the flag as it did before F-246 (a control: what held this PC). */
    private static PossiblyFlying rawWordHolds(ControlLink l) {
        PossiblyFlying raw = new PossiblyFlying(MonoClock::ms);
        raw.attach(l, "PCZulu", () -> PossiblyFlying.of(l.getTelemetry().getStatus()));
        return raw;
    }

    @Test
    void stopWatchingAnArmedFlightHoldsNothingHere() throws Exception {
        PcConfig config = pilotPcFlying();
        // WATCH: as Connection.open makes a spectator's link to a pilot PC picked by name
        link = new ControlLink(config, InetAddress.getByName(pilot.address()), pilot.port(), 0);
        link.enableSpectators(false, 300);
        link.watchOnly(true);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.SPECTATING, 8000, "watching the pilot PC");
        PossiblyFlying raw = rawWordHolds(link);
        waitFor(raw::holds, 25_000, "the watched drone's ARMED on the spectator's link");

        // as MainWindow.connect attaches it, and MainWindow.disconnect lets it go at STOP WATCHING
        PossiblyFlying flag = new PossiblyFlying(MonoClock::ms);
        Supplier<PossiblyFlying.Word> word = MainWindow.flyingWord(link);
        if (word != null) flag.attach(link, "PCZulu", word);
        assertFalse(flag.holds(), "watching: nothing flies here - " + flag.reason());
        boolean watching = link.isSpectator() || link.isWatchOnly();
        flag.detach(link);
        link.close();
        assertFalse(flag.holds(), "STOP WATCHING holds nothing: " + flag.reason());
        assertFalse(flag.resumable(), "no IT'S DOWN - RESUME");
        assertEquals("Stopped watching.", MainWindow.disconnectWords(watching, false, false, false), "the watching ended - no sticks to stop");
        assertEquals("Disconnected. No more sticks: Betaflight fails safe.", MainWindow.disconnectWords(false, false, false, false),
                "a pilot's link as before");
    }

    /**
     * PILOT UAV on a phone another PC flies: the link turns spectator before it ever flew here - it says nothing to the
     * flag either.
     */
    @Test
    void aPilotsLinkTurnedSpectatorBeforeItFlewHereHoldsNothing() throws Exception {
        PcConfig config = pilotPcFlying();
        waitFor(() -> pilot.drone() != null && pilot.drone().isArmed(), 25_000, "the pilot PC's drone armed");
        // as Connection.open makes a pilot's link to a phone
        link = new ControlLink(config, pilot.drone().address(), pilot.drone().port(), 0);
        link.enableSpectators(false, 300);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.SPECTATING, 10_000, "told another PC flies: watching");
        assertFalse(link.wasEverReady());
        PossiblyFlying raw = rawWordHolds(link);
        waitFor(raw::holds, 15_000, "the watched drone's ARMED on the link");

        PossiblyFlying flag = new PossiblyFlying(MonoClock::ms);
        Supplier<PossiblyFlying.Word> word = MainWindow.flyingWord(link);
        assertNotNull(word, "a pilot's link is attached");
        flag.attach(link, pilot.drone().name(), word);
        assertFalse(flag.holds(), "it never flew here: " + flag.reason());
        flag.detach(link);
        assertFalse(flag.holds(), "nor after: " + flag.reason());
    }

    /** A pilot's link that flies says what its flight controller says, as before F-246 (its lost-drone rules unchanged). */
    @Test
    void aLinkThatFliesIsReadAsBefore() throws Exception {
        PcConfig config = PcConfig.defaults();
        fleet = new Fleet(config, null, log::add);
        var drone = fleet.add(fleet.freeName(), Fleet.DEFAULT_LAT, Fleet.DEFAULT_LON, 0);
        link = new ControlLink(config, drone.address(), drone.port(), 0);
        link.enableSpectators(false, 300);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 10_000, "the pilot's link up");
        waitFor(() -> link.getTelemetry().getStatus() != null, 5000, "its flight controller's status");
        Supplier<PossiblyFlying.Word> word = MainWindow.flyingWord(link);
        assertNotNull(word);
        PossiblyFlying.Word said = word.get(), fc = PossiblyFlying.of(link.getTelemetry().getStatus());
        assertEquals(fc.armed(), said.armed());
        assertTrue(said.at() > 0 && Math.abs(said.at() - fc.at()) < 1000, "its word as the FC said it: " + said + " / " + fc);
    }
}
