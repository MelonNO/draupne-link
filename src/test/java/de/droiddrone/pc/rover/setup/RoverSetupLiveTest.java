package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.Names;
import de.droiddrone.pc.PcConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8: the factory the wizard's state takes - the real router, camera and link checks over one link, the Pi's
 * steps kept; the rover they talk to is the one the Pi install named, else the main window's chosen rover.
 */
class RoverSetupLiveTest {
    @Test
    void theRealChecksAndThePisStepsKept() throws Exception {
        RoverSetupSteps base = RoverSetupSteps.later();
        RoverSetupSteps live = RoverSetupLive.with(base, PcConfig.defaults(), () -> null, l -> { });
        assertSame(base.pi, live.pi, "the Pi's steps are the Pi install's");
        assertInstanceOf(RoverRouterCheck.class, live.router);
        assertInstanceOf(RoverCameraCheck.class, live.camera);
        assertInstanceOf(RoverBenchCheck.class, live.link);
        RoverSetupSteps.Outcome o = live.link.run(RoverSetupSteps.LinkStep.CONNECT, l -> { });
        assertFalse(o.done(), "no rover known: nothing connected");
        assertTrue(o.line().contains("PI INSTALL"), o.line());
        live.link.close();
    }

    @Test
    void theRoverChosenInTheMainWindowOrTheOneInstalled() throws Exception {
        PcConfig c = PcConfig.defaults();
        c.set(Names.PHONE_NAME_KEY, "RoverBravo");
        c.set("ip", "192.0.2.10");
        AppBench.Target t = RoverSetupLive.appTarget(c, null, () -> null).get();
        assertNotNull(t);
        assertEquals("RoverBravo", t.name());
        assertEquals("192.0.2.10", t.ip().getHostAddress());
        assertNull(RoverSetupLive.appTarget(c, null, () -> "RoverCharlie").get(), "the installed one, its address not known yet: none");
        c.set(Names.PHONE_NAME_KEY, "Mobile A");
        assertNull(RoverSetupLive.appTarget(c, null, () -> null).get(), "a drone's phone chosen: no rover");
    }
}
