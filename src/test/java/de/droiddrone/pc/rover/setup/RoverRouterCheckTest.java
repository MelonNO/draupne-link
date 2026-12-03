package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.rover.RoverLanWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.virt.VirtualRover;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8: the router CHECK for a router that is set up, through the rover's Pi (ROVER_SET 160, its answer in the
 * rover's state): one plain line per check, OK or what to do; this PC sets nothing up on the router (said, greyed).
 */
class RoverRouterCheckTest {
    /** A made-up rover link: the Pi's answer comes in the state once asked (null: a Pi too old to know the ask). */
    static final class MadeUp implements RoverBench {
        volatile RoverLanWire.Lan answer;
        volatile boolean asked;

        @Override
        public String connect(long timeoutMs) {
            return null;
        }

        @Override
        public String name() {
            return "RoverBravo";
        }

        @Override
        public boolean connected() {
            return true;
        }

        @Override
        public RoverWire.State state() {
            RoverWire.State s = new RoverWire.State();
            if (asked && answer != null) s.extras.put(RoverLanWire.EXTRA_ID, answer.encode());
            return s;
        }

        @Override
        public int mode() {
            return 0;
        }

        @Override
        public void pad(PadState p) {
        }

        @Override
        public void frames(boolean on) {
        }

        @Override
        public void disarm() {
        }

        @Override
        public void close() {
        }

        @Override
        public boolean ask(int item, int value) {
            asked = item == RoverLanWire.SET_LAN_CHECK;
            return true;
        }

        @Override
        public int answer(int item) {
            return asked && answer == null ? RoverWire.RESULT_UNKNOWN_ITEM : asked ? RoverWire.RESULT_DONE : -1;
        }
    }

    private final MadeUp rover = new MadeUp();
    private final RoverRouterCheck check = new RoverRouterCheck(rover);
    private final List<String> lines = new CopyOnWriteArrayList<>();

    private static RoverLanWire.Lan lan(int flags, String pi) {
        return new RoverLanWire.Lan(1, RoverLanWire.PHASE_DONE, flags, RoverLanWire.ip("192.168.144.1"), RoverLanWire.ip(pi), 24,
                RoverLanWire.ip("192.168.144.25"), 8554, RoverLanWire.ip("192.168.144.14"), "eth0");
    }

    private String all() {
        return String.join("\n", lines);
    }

    @Test
    void aRouterSetUpWithEverythingAnswering() {
        rover.answer = lan(RoverLanWire.GATEWAY | RoverLanWire.INTERNET | RoverLanWire.CAMERA | RoverLanWire.PIXHAWK | RoverLanWire.FIXED, "192.168.144.26");
        RoverSetupSteps.Outcome o = check.check(lines::add);
        assertTrue(o.done(), all());
        assertTrue(all().contains("OK: gateway 192.168.144.1 answers"), all());
        assertTrue(all().contains("OK: internet"), all());
        assertTrue(all().contains("OK: camera 192.168.144.25:8554 answers"), all());
        assertTrue(all().contains("OK: Pixhawk 192.168.144.14 answers"), all());
        assertTrue(all().contains("OK: the Pi is 192.168.144.26 on eth0, a fixed address"), all());
        assertFalse(all().contains("TO DO"), all());
    }

    @Test
    void eachMissingThingSaysWhatToDo() {
        rover.answer = lan(RoverLanWire.GATEWAY | RoverLanWire.DHCP, "192.168.144.57");
        RoverSetupSteps.Outcome o = check.check(lines::add);
        assertFalse(o.done(), "no internet, no camera: not done " + all());
        assertTrue(all().contains("TO DO: no internet"), all());
        assertTrue(all().contains("TO DO: the camera does not answer"), all());
        assertTrue(all().contains("by DHCP"), all());
        assertTrue(all().contains("Pixhawk 192.168.144.14 not on the network"), "said, not required (USB): " + all());
    }

    @Test
    void aPiProgramWithoutTheCheckSaysUpdateIt() {
        rover.answer = null;
        RoverSetupSteps.Outcome o = check.check(lines::add);
        assertFalse(o.done());
        assertTrue(o.line().contains("PI INSTALL"), o.line());
    }

    @Test
    void thisPcSetsNothingUpOnTheRouter() {
        assertNotNull(check.setUpRefused(), "greyed with the reason");
        assertTrue(check.setUpRefused().contains("router's own page"), check.setUpRefused());
        assertFalse(check.apply("made-up".toCharArray(), "", l -> { }).done());
        assertTrue(String.join("\n", check.plan("")).contains("router's own page"), check.plan("").toString());
    }

    @Test
    void throughAVirtualRoverTheAskReachesThePiAndItsAnswerComesBack() throws Exception {
        PcConfig config = PcConfig.defaults();
        try (VirtualRover v = VirtualRover.onLoopback(config.getKey(), "RoverBravo")) {
            AppBench bench = new AppBench(config, () -> new AppBench.Target("RoverBravo", v.address(), v.port()), lines::add);
            try {
                RoverSetupSteps.Outcome o = new RoverRouterCheck(bench).check(lines::add);
                assertFalse(o.done(), all());
                assertTrue(o.line().contains("virtual rover"), "the Pi's own answer came back: " + o.line());
            } finally {
                bench.close();
            }
        }
    }
}
