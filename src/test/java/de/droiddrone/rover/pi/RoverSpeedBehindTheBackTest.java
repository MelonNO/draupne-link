package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** WP_SPEED / RTL_SPEED changed on the Pixhawk behind the Pi's back and unannounced: read again and written back within seconds. */
class RoverSpeedBehindTheBackTest {
    @TempDir
    Path state;
    private RoverPi pi;
    private MissionFakeWire wire;

    @AfterEach
    void down() {
        if (pi != null) pi.close();
        if (wire != null) wire.close();
    }

    @Test
    void changedSilentlyWrittenBack() throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        FakeArduRover rover = new FakeArduRover();
        wire = new MissionFakeWire(rover);
        RoverPi.Options o = new RoverPi.Options();
        o.bind = InetAddress.getLoopbackAddress();
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        pi = new RoverPi(o, wire).start();
        Waits.waitFor(() -> pi.speedOnPixhawk(), 6000, "the limit on the Pixhawk");
        float cruise = (float) pi.drive().autoCruiseMs();
        rover.params.put("WP_SPEED", 4f); // no PARAM_VALUE: nobody told
        rover.params.put("RTL_SPEED", 3f);
        Waits.waitFor(() -> Math.abs(rover.params.get("WP_SPEED") - cruise) < 1e-4 && rover.params.get("RTL_SPEED") == 0f,
                RoverPi.SPEED_READ_MS + 6000, "written back");
    }
}
