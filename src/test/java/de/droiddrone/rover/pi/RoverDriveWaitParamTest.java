package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The pilot's link-loss wait reaches the Pixhawk's drive-back script (DRV_WAIT; driving back off = 0), unlocked only. */
class RoverDriveWaitParamTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private MissionFakeWire wire;
    private RoverPi pi;
    private RawPc pc;

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (wire != null) wire.close();
    }

    @Test
    void theWaitWrittenAsTheScriptsParameter() throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        FakeArduRover rover = new FakeArduRover();
        rover.params.put("DRV_WAIT", 7f); // a value left from before: driving back is off on this Pi
        wire = new MissionFakeWire(rover);
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        pi = new RoverPi(o, wire).start();
        Waits.waitFor(() -> rover.params.get("DRV_WAIT") == 0f, 5000, "off: DRV_WAIT 0");
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        long end = FcLink.now() + 5000;
        while (!pi.link().roverAware() && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        pc.set(1, RoverDriveWire.SET_LINKLOSS_WAIT, 30);
        Waits.waitFor(() -> rover.params.get("DRV_WAIT") == 30f, 5000, "on: DRV_WAIT 30");
        // locked: not written
        pi.lock().set(true);
        int sets = wire.paramSets.size();
        pc.set(2, RoverDriveWire.SET_LINKLOSS_WAIT, RoverDriveWire.WAIT_NEVER);
        Thread.sleep(3000);
        assertEquals(sets, wire.paramSets.size(), "locked: nothing written");
        assertEquals(30f, rover.params.get("DRV_WAIT"));
    }
}
