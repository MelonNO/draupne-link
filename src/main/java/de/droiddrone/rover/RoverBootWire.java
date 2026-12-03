package de.droiddrone.rover;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Round 9 (the pilot: "In the Rover menu include a boot section where the user can autolevel the rover and calibrate the
 * compass"): ROVER > BOOT's two requests the Pi runs itself on the Pixhawk - {@link #SET_LEVEL} and {@link #SET_COMPASS} -
 * and ROVER_STATE's extra {@link #EXTRA_ID} with how they went and what the Pixhawk says now (RoverWire's table: SET
 * 176-191 boot, extras 96-111 boot). Each is refused while the rover is armed, while no Pixhawk answers and from a
 * watcher's session; one at a time. Plain Java, no AWT.
 */
public final class RoverBootWire {
    private RoverBootWire() {}

    /** ROVER_STATE extra: the boot part's state. */
    public static final int EXTRA_ID = 96;
    /** ROVER_SET: level the rover (any value) - it stands still on flat ground. Answered RESULT_WORKING, the end in the extra. */
    public static final int SET_LEVEL = 176;
    /**
     * ROVER_SET: calibrate the compass by a known heading - value: where the nose points, true, in tenths of a degree
     * (0 - 3599). Answered RESULT_WORKING, the end in the extra.
     */
    public static final int SET_COMPASS = 177;
    /**
     * ROVER_SET (round 11, the pilot: "add a setting in under the rover menu that reveres the steering direction"): the
     * steering output's direction on the Pixhawk - value 1 reversed, 0 normal. The Pi writes SERVOn_REVERSED of the output
     * whose SERVOn_FUNCTION is ground steering (26) and reads it back. Answered RESULT_WORKING, the end in the extra.
     */
    public static final int SET_STEERING_REVERSED = 178;

    /** What runs now. */
    public static final int JOB_NONE = 0, JOB_LEVEL = 1, JOB_COMPASS = 2, JOB_STEERING = 3;

    /** How a request ended. */
    public static final int RESULT_NONE = 0, RESULT_DONE = 1, RESULT_REFUSED_ARMED = 2, RESULT_NO_FC = 3,
            /** Another request still runs. */
            RESULT_BUSY = 4,
            /** The compass needs a position: no GPS fix. */
            RESULT_NO_POSITION = 5,
            /** The Pixhawk said no ({@link Boot#said} has its words). */
            RESULT_FAILED = 6,
            /** The Pixhawk did not answer in time. */
            RESULT_TIMEOUT = 7,
            /** The Pixhawk took it, but nothing changed (the compass's offsets still 0; the steering's value not the one asked). */
            RESULT_NOT_TAKEN = 8,
            /** No output of the Pixhawk is ground steering (no SERVOn_FUNCTION 26). */
            RESULT_NO_STEERING = 9;

    /**
     * The steering output's direction as the Pixhawk says it ({@link Boot#steering}). NOT_HERE: the rover's Pi is older
     * and does not say it (only the decoder gives it; such a state is encoded without the steering's bytes).
     */
    public static final int STEERING_NOT_HERE = -1, STEERING_ASKING = 0, STEERING_NORMAL = 1, STEERING_REVERSED = 2,
            /** No output is ground steering. */
            STEERING_NONE = 3;

    /** What the Pi knows of the Pixhawk now. */
    public static final int COMPASS_ON = 1,
            /** The first compass's offsets are not all 0 (ArduPilot's "configured"). */
            COMPASS_CALIBRATED = 2,
            /** A 3D GPS fix. */
            GPS_FIX = 4,
            /** The accelerometers' offsets are not all 0. */
            ACCEL_CALIBRATED = 8,
            /** The pre-arm checks were run after the last request: {@link #ACCEL_OK}, {@link #COMPASS_OK} say how they went. */
            CHECKED = 16,
            /** ... and none of them was about the accelerometers. */
            ACCEL_OK = 32,
            /** ... and none of them was about the compass. */
            COMPASS_OK = 64,
            /** The Pixhawk's own pre-arm bit (SYS_STATUS), heard within 3 s: {@link #PREARM_OK} is known. */
            PREARM_KNOWN = 128,
            /** The pre-arm checks pass (the arming checks are clean). */
            PREARM_OK = 256,
            /** The last LEVEL was the simple accelerometer calibration (they were never calibrated); else ArduPilot's "level". */
            LEVEL_WAS_ACCEL_CAL = 512;

    /**
     * The boot part's state: its count of requests, what runs, how the last LEVEL and the last COMPASS ended, what is known
     * (flags), the heading the last COMPASS was given (tenths of a degree), and the Pixhawk's words about the last request
     * (its refusal, or its first pre-arm complaint after it; "" for none). Round 11: how the last STEERING request ended,
     * the steering's direction (STEERING_*) and its output (1 - 16; 0 not known) - three bytes after the words, so an
     * older reader (which stops after the words) reads the rest as before.
     */
    public record Boot(int count, int running, int levelResult, int compassResult, int flags, int headingX10, String said,
                       int steeringResult, int steering, int steeringOutput) {
        public static final int MAX_SAID = 60;

        /** A state without the steering (as an older Pi sends it). */
        public Boot(int count, int running, int levelResult, int compassResult, int flags, int headingX10, String said) {
            this(count, running, levelResult, compassResult, flags, headingX10, said, RESULT_NONE, STEERING_NOT_HERE, 0);
        }

        public boolean has(int flag) {
            return (flags & flag) != 0;
        }

        public byte[] encode() {
            try {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                DataOutputStream o = new DataOutputStream(b);
                o.writeByte(1);
                o.writeShort(count);
                o.writeByte(running);
                o.writeByte(levelResult);
                o.writeByte(compassResult);
                o.writeShort(flags);
                o.writeShort(headingX10);
                byte[] s = (said == null ? "" : said).getBytes(StandardCharsets.UTF_8);
                int n = Math.min(s.length, MAX_SAID);
                o.writeByte(n);
                o.write(s, 0, n);
                if (steering != STEERING_NOT_HERE) {
                    o.writeByte(steeringResult);
                    o.writeByte(steering);
                    o.writeByte(steeringOutput);
                }
                return b.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        /** Null for anything that is not one (none, a newer version, too short). */
        public static Boot decode(byte[] d) {
            if (d == null || d.length < 11 || d[0] != 1) return null;
            try {
                DataInputStream i = new DataInputStream(new ByteArrayInputStream(d));
                i.readByte();
                int count = i.readUnsignedShort(), running = i.readUnsignedByte(), level = i.readUnsignedByte(), compass = i.readUnsignedByte();
                int flags = i.readUnsignedShort(), heading = i.readUnsignedShort();
                int n = i.readUnsignedByte();
                byte[] s = new byte[n];
                i.readFully(s);
                String said = new String(s, StandardCharsets.UTF_8);
                if (i.available() < 3) return new Boot(count, running, level, compass, flags, heading, said); // an older Pi
                return new Boot(count, running, level, compass, flags, heading, said, i.readUnsignedByte(), i.readUnsignedByte(), i.readUnsignedByte());
            } catch (IOException e) {
                return null;
            }
        }
    }
}
