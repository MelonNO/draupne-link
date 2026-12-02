package de.droiddrone.pc.gui;

import de.droiddrone.common.DataReader;
import de.droiddrone.common.DataWriter;
import de.droiddrone.common.FcCommon;
import de.droiddrone.common.FcInfo;
import de.droiddrone.common.TelemetryData;
import de.droiddrone.common.TelemetryRecords;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The panel's warnings (battery, tilt, GPS) and the pack, from the rover's telemetry; nothing asked of the rover. */
class RoverPanelWarningsTest {
    static final FcInfo ROVER = new FcInfo(FcInfo.FC_VARIANT_ARDUPILOT, 4, 7, 3, 0, 0, 3, 10);
    long now = MonoClock.ms();
    int sent;
    final FcTelemetry telemetry = new FcTelemetry();
    final RoverLinkPort port = new RoverLinkPort() {
        @Override
        public boolean send(byte packetId, byte[] payload) {
            sent++;
            return true;
        }

        @Override
        public boolean stop() {
            sent++;
            return true;
        }

        @Override
        public boolean go() {
            sent++;
            return true;
        }

        @Override
        public int mode() {
            return RoverRules.MODE_MANUAL;
        }

        @Override
        public boolean isGroundVehicle() {
            return true;
        }

        @Override
        public FcTelemetry telemetry() {
            return telemetry;
        }
    };
    final GamepadInput.Source noPads = new GamepadInput.Source() {
        @Override
        public List<Joystick.Info> pads() {
            return List.of();
        }

        @Override
        public PadState read(Joystick.Info pad) {
            return null;
        }

        @Override
        public boolean isPad(Joystick.Info device) {
            return false;
        }
    };
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now),
            new GamepadInput(noPads), () -> RoverDriving.Pick.AUTO, () -> now);

    void feed(TelemetryData... records) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        for (TelemetryData r : records) TelemetryRecords.write(r, ROVER, out);
        telemetry.parse(new DataReader(bytes.toByteArray(), true), ROVER);
    }

    static TelemetryData sysStatus(int mv) {
        DataWriter w = new DataWriter(true);
        w.writeByte((byte) 4);
        w.writeShort((short) mv);
        w.writeByte((byte) 80);
        return new TelemetryData(FcCommon.DD_MAVLINK_SYS_STATUS, w.getData());
    }

    static TelemetryData mode() {
        DataWriter w = new DataWriter(true);
        w.writeInt(0);
        w.writeBoolean(true);
        return new TelemetryData(FcCommon.DD_MAVLINK_MODE, w.getData());
    }

    @Test
    void criticalAndNoGpsShownTheRoverAskedNothing() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try {
                RoverPanel p = new RoverPanel();
                p.follow(driving);
                assertNull(p.warningsText());
                assertNull(p.batteryText());
                for (int i = 0; i < 50; i++) { // 5 s of a 4S at 2.9 V a cell
                    feed(mode(), sysStatus(11_600));
                    p.follow(driving);
                    now += 100;
                }
                assertEquals("4S 11.6 V", p.batteryText());
                assertEquals("BATTERY CRITICAL   NO GPS", p.warningsText());
                assertEquals(0, sent, "warnings only: nothing sent");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
    }
}
