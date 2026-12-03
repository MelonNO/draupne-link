package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.setup.BetaflightUsb;
import de.droiddrone.pc.setup.ardu.ArduUsb;
import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8: the rover setup's USB search against made-up ports. A Pixhawk 6X with PX4 (vendor 0x3185, PX4's own) is
 * looked at; one board on two ports (ArduPilot's second USB port, MAVLink on the first rover) is one board; two
 * boards are still refused; ports that say nothing, or that another program holds, are named.
 */
class RoverUsbTest {
    private final Map<String, Supplier<MavSession.Wire>> usb = new LinkedHashMap<>();
    private final List<FakeRoverBoard> boards = new ArrayList<>();

    private void plug(String port, Supplier<MavSession.Wire> wire) {
        usb.put(port, wire);
        BetaflightUsb.use(new BetaflightUsb.Usb() {
            public List<BetaflightUsb.Port> ports() {
                List<BetaflightUsb.Port> l = new ArrayList<>();
                for (String n : usb.keySet()) l.add(new BetaflightUsb.Port(n, "made up " + n));
                return l;
            }

            public BetaflightUsb.Wire open(BetaflightUsb.Port port) throws IOException {
                throw new IOException("no Betaflight here");
            }
        });
        ArduUsb.use(p -> usb.get(p.systemName()).get());
    }

    private FakeRoverBoard board() {
        FakeRoverBoard b = new FakeRoverBoard();
        boards.add(b);
        return b;
    }

    @AfterEach
    void tearDown() {
        ArduUsb.use(null);
        BetaflightUsb.use(null);
        for (FakeRoverBoard b : boards) b.close();
    }

    @Test
    void aPixhawkWithPx4OrItsBootloaderIsLookedAt() {
        assertTrue(RoverUsb.px4Port(0x3185, ""), "PX4's vendor id on the 6X");
        assertTrue(RoverUsb.px4Port(0, "PX4 FMU v6X.x (COM7)"));
        assertTrue(RoverUsb.px4Port(0, "PX4 BL FMU v6X.x"), "its bootloader");
        assertFalse(RoverUsb.px4Port(0x0403, "USB Serial Port (COM3)"), "an FTDI cable is not a PX4 board");
        assertFalse(RoverUsb.px4Port(0x1209, "ArduPilot (COM5)"), "ArduPilot's own: the drones' list has it already");
    }

    @Test
    void oneBoardOnTwoPortsIsOneBoard() throws Exception {
        FakeRoverBoard a = board(), second = board();
        second.uid = a.uid; // the same chip: the board's other USB port
        plug("COMFAKE1", a::reopen);
        plug("COMFAKE2", second::reopen);
        RoverUsb.Search s = RoverUsb.find();
        assertNotNull(s.found());
        assertEquals("COMFAKE1", s.found().port().systemName(), "the first port");
        assertEquals(List.of(), s.silent());
        assertTrue(s.found().session().heartbeatFresh());
        s.found().session().close();
    }

    @Test
    void twoBoardsAreRefusedAndBothLetGo() throws Exception {
        FakeRoverBoard a = board(), b = board();
        b.uid = a.uid + 1; // another chip
        plug("COMFAKE1", a::reopen);
        plug("COMFAKE2", b::reopen);
        IOException e = assertThrows(IOException.class, RoverUsb::find);
        assertTrue(e.getMessage().contains("COMFAKE1, COMFAKE2") && e.getMessage().contains("plug in one"), e.getMessage());
        assertThrows(IOException.class, () -> a.write(new byte[1]), "its port let go");
        assertThrows(IOException.class, () -> b.write(new byte[1]), "its port let go");
    }

    @Test
    void twoBoardsWithTheSameSystemIdButNoChipIdAreRefused() throws Exception {
        FakeRoverBoard a = board(), b = board();
        a.uid = 0; // say no chip id: not provably one board
        b.uid = 0;
        plug("COMFAKE1", a::reopen);
        plug("COMFAKE2", b::reopen);
        assertThrows(IOException.class, RoverUsb::find);
    }

    @Test
    void aSilentPortIsNamed() throws Exception {
        plug("COMFAKE7", () -> new MavSession.Wire() {
            public void write(byte[] data) {
            }

            public int read(byte[] buf, int timeoutMs) {
                try {
                    Thread.sleep(Math.min(timeoutMs, 50));
                } catch (InterruptedException e) {
                    return 0;
                }
                return 0;
            }

            public void close() {
            }
        });
        RoverUsb.Search s = RoverUsb.find();
        assertNull(s.found());
        assertEquals(List.of("COMFAKE7"), s.silent().stream().map(BetaflightUsb.Port::systemName).toList());
        assertEquals(List.of("Silent: COMFAKE7 - made up COMFAKE7"), PixhawkWords.ports(s.silent(), s.busy()));
    }

    @Test
    void aPx4BoardIsFoundAndSaysPx4() throws Exception {
        MadeUpPx4Board p = new MadeUpPx4Board();
        try {
            plug("COMFAKE7", () -> p);
            RoverUsb.Search s = RoverUsb.find();
            assertNotNull(s.found(), "PX4 speaks MAVLink: found");
            assertEquals(BoardInfo.AUTOPILOT_PX4, s.found().session().autopilot());
            BoardInfo i = BoardInfo.read(s.found().session());
            assertTrue(i.px4());
            assertEquals("PX4 1.15.4", i.firmware());
            assertEquals(-1, i.boardId(), "PX4's board_version is no ArduPilot board id");
            assertFalse(RoverSetupWriter.isArduRover(s.found().session()));
            s.found().session().close();
        } finally {
            p.close();
        }
    }
}
