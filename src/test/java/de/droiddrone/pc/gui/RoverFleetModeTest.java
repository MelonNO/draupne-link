package de.droiddrone.pc.gui;

import de.droiddrone.pc.Connection;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FleetManager;
import de.droiddrone.pc.NameService;
import de.droiddrone.pc.NameServiceAccess;
import de.droiddrone.pc.Names;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.overwatch.ClipIndex;
import de.droiddrone.pc.overwatch.OverwatchHub;
import de.droiddrone.pc.setup.Tailscale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5 (the pilot's DEMO, 2 Dec: "Fleet: OVERWATCH queued for RoverZulu - sent when it listens", 15 min later
 * "queued OVERWATCH dropped - not reached"): FLEET's queue reaches only a drone's phone app (its scan answer, its
 * check-in) - a rover's Pi takes no queued mode. A rover's power press away from its link is refused at once with why,
 * never queued to die; a drone's is queued as before.
 */
class RoverFleetModeTest {
    @TempDir
    Path dir;

    private final List<String> log = new CopyOnWriteArrayList<>();
    private NameService nameService;
    private FleetManager fleet;
    private OverwatchHub hub;
    private FleetController fleets;

    @BeforeEach
    void setUp() throws Exception {
        PcConfig config = PcConfig.defaults();
        Names names = new Names(config, m -> m.forEach(config::set));
        Tailscale.Status network = new Tailscale.Status(true, true, "Running", "", "127.0.0.2", "this-pc", List.of());
        nameService = new NameService(config, names, () -> network, 0, false, m -> m.forEach(config::set), log::add);
        NameServiceAccess.noVirtualFleet(nameService);
        fleet = new FleetManager(config.getKey(), 7777, "", m -> { }, log::add);
        hub = new OverwatchHub(new ClipIndex(dir));
        PowerController power = new PowerController(new PowerController.Host() {
            @Override public String nameAt(String ip) { return names.nameAt(ip); }
            @Override public boolean observed(String name) { return false; }
            @Override public void observedCheckIn(String ip, String name) { }
            @Override public void logLater(String line) { log.add(line); }
            @Override public void saveAsleep(String s) { }
        }, System::currentTimeMillis);
        fleets = new FleetController(fleet, config, names, nameService, hub, power, new ConcurrentHashMap<>(), new ConcurrentHashMap<>(),
                new FleetController.Host() {
                    @Override public Connection connection() { return null; }
                    @Override public int detectionFor(String phone) { return 2; }
                    @Override public boolean mutedFor(String phone) { return false; }
                    @Override public void saveWatched() { }
                    @Override public void logLine(String text) { log.add(text); }
                    @Override public MapWindow mapWindowIfOpened() { return null; }
                });
        names.seen(new Names.Reply(Names.Kind.ROVER, "RoverZulu", "Pi 5", "rover-1.0"), "127.0.0.83", "rover");
        names.seen(new Names.Reply(Names.Kind.PHONE, "MobileZulu", "Pixel 8", "2.3.0-pc.67"), "127.0.0.11", "pixel-8");
    }

    @AfterEach
    void tearDown() {
        nameService.stop();
        hub.close();
    }

    @Test
    void aRoversModeAwayFromItsLinkIsRefusedWithWhyNotQueued() {
        for (int mode : new int[]{ControlLink.POWER_OVERWATCH, ControlLink.POWER_STANDBY}) {
            String why = fleets.requestWhy("RoverZulu", mode, de.droiddrone.common.SleepCheck.ALWAYS);
            assertEquals(FleetController.ROVER_OVER_ITS_LINK, why, "said at the button");
            assertNull(fleet.wanted("RoverZulu"), "nothing queued that can never reach it");
            assertEquals("NOT NOW", FleetController.refusalTitle(mode, why));
        }
        assertTrue(log.stream().noneMatch(s -> s.contains("queued for RoverZulu")), String.join("\n", log));
        assertTrue(FleetController.ROVER_OVER_ITS_LINK.length() <= 60, "short: " + FleetController.ROVER_OVER_ITS_LINK);
    }

    @Test
    void aDronesModeIsQueuedAsBefore() {
        assertNull(fleets.requestWhy("MobileZulu", ControlLink.POWER_OVERWATCH, 5));
        FleetManager.Wanted w = fleet.wanted("MobileZulu");
        assertNotNull(w, "queued for its next scan answer or check-in");
        assertEquals(ControlLink.POWER_OVERWATCH, w.mode());
        assertEquals(5, w.intervalMin());
        assertTrue(log.contains("Fleet: OVERWATCH queued for MobileZulu - sent when it listens."), String.join("\n", log));
    }
}
