package de.droiddrone.rover;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Round 8: the setup's check of the rover's router, done by the Pi (it sits on the router's network): ROVER_SET
 * {@link #SET_LAN_CHECK} asks for one check; ROVER_STATE's extra {@link #EXTRA_ID} carries the last one's answer
 * (RoverWire's table: extras 32-47 parked, router, health; SET 160-175 the setup's checks). Plain Java, no AWT.
 */
public final class RoverLanWire {
    private RoverLanWire() {}

    /** ROVER_STATE extra: the last LAN check. */
    public static final int EXTRA_ID = 35;
    /** ROVER_SET: check the router's network now (any value). Answered RESULT_WORKING, the answer in the extra. */
    public static final int SET_LAN_CHECK = 160;

    /** The check: running or done. */
    public static final int PHASE_RUNNING = 1, PHASE_DONE = 2;
    /** What answered. */
    public static final int GATEWAY = 1, INTERNET = 2, CAMERA = 4, PIXHAWK = 8,
            /** The Pi's LAN address is set by hand (not DHCP's). */
            FIXED = 16,
            /** The Pi's LAN address came by DHCP. */
            DHCP = 32,
            /** A virtual rover: no router, nothing checked. */
            VIRTUAL = 64,
            /** The Pi's settings name no camera stream (CAMERA_URL). */
            NO_CAMERA_URL = 128;

    /**
     * One check's answer: its number (the Pi counts them), running or done, what answered (flags), the gateway, the
     * Pi's own LAN address and prefix, the camera's address and port, the Pixhawk's address (0: none known), the LAN's
     * interface ("eth0").
     */
    public record Lan(int count, int phase, int flags, int gateway, int piIp, int prefix, int cameraIp, int cameraPort, int pixhawkIp,
                      String iface) {
        public boolean has(int flag) {
            return (flags & flag) != 0;
        }

        public byte[] encode() {
            try {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                DataOutputStream o = new DataOutputStream(b);
                o.writeByte(1);
                o.writeShort(count);
                o.writeByte(phase);
                o.writeShort(flags);
                o.writeInt(gateway);
                o.writeInt(piIp);
                o.writeByte(prefix);
                o.writeInt(cameraIp);
                o.writeShort(cameraPort);
                o.writeInt(pixhawkIp);
                String i = iface == null ? "" : iface.length() > 15 ? iface.substring(0, 15) : iface;
                o.writeUTF(i);
                return b.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        /** Null for none, another version, or one cut short. */
        public static Lan decode(byte[] b) {
            if (b == null || b.length < 2 || (b[0] & 0xFF) < 1) return null;
            try {
                DataInputStream i = new DataInputStream(new ByteArrayInputStream(b, 1, b.length - 1));
                return new Lan(i.readUnsignedShort(), i.readUnsignedByte(), i.readUnsignedShort(), i.readInt(), i.readInt(), i.readUnsignedByte(),
                        i.readInt(), i.readUnsignedShort(), i.readInt(), i.readUTF());
            } catch (IOException e) {
                return null;
            }
        }

        public static Lan of(RoverWire.State s) {
            return s == null ? null : decode(s.extra(EXTRA_ID));
        }
    }

    /** "192.168.144.1" from its int (big-endian); "?" for 0. */
    public static String ip(int a) {
        return a == 0 ? "?" : (a >>> 24) + "." + (a >>> 16 & 255) + "." + (a >>> 8 & 255) + "." + (a & 255);
    }

    /** The int of "192.168.144.1"; 0 when it is none. */
    public static int ip(String s) {
        if (s == null) return 0;
        String[] p = s.trim().split("\\.");
        if (p.length != 4) return 0;
        int a = 0;
        try {
            for (String x : p) {
                int v = Integer.parseInt(x);
                if (v < 0 || v > 255) return 0;
                a = a << 8 | v;
            }
        } catch (NumberFormatException e) {
            return 0;
        }
        return a;
    }
}
