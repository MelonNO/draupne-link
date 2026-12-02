package de.droiddrone.pc.rover.setup;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_file_transfer_protocol;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * MAVLink FTP (FILE_TRANSFER_PROTOCOL, 110) to an ArduPilot board over a {@link MavSession}: the few operations the
 * rover setup needs to put its switch script on the Pixhawk's SD card - list a folder, make one, write a file, read it
 * back, remove one. ArduPilot's own server (GCS_FTP): one request at a time, each answered with ACK or NAK; a request
 * sent again with the same sequence number gets the same answer again, so a lost answer is asked for again unchanged.
 * Paths as ArduPilot takes them: "/APM/scripts" on the SD card; the simulator's are its folder's ("scripts").
 * <p>
 * Blocks its caller (a setup page's worker, never Swing's). The board must be disarmed: the callers check.
 */
public final class MavFtp {
    static final int TERMINATE = 1, RESET = 2, LIST = 3, OPEN_RO = 4, READ = 5, CREATE = 6, WRITE = 7, REMOVE = 8, MKDIR = 9,
            ACK = 128, NAK = 129;
    /** NAK codes (the answer's first data byte); FAIL_ERRNO carries errno in the second. */
    static final int FAIL = 1, FAIL_ERRNO = 2, EOF = 6, EXISTS = 8, NOT_FOUND = 10;
    static final int ERRNO_NOT_FOUND = 2, ERRNO_EXISTS = 17;
    /** Data bytes in one message. */
    public static final int DATA_MAX = 239;
    static final int MSG_ID = msg_file_transfer_protocol.MAVLINK_MSG_ID_FILE_TRANSFER_PROTOCOL;
    /** ArduPilot's own component (the autopilot). */
    static final int TARGET_COMPONENT = 1;

    private final MavSession fc;
    private final long timeoutMs;
    private int seq;

    /** One answer: ACK or NAK, the session, the size and offset, and the data bytes. */
    record Reply(int opcode, int reqOpcode, int session, int size, long offset, byte[] data) {
        boolean ack() {
            return opcode == ACK;
        }

        int error() {
            return data.length > 0 ? data[0] & 0xff : FAIL;
        }

        int errno() {
            return data.length > 1 ? data[1] & 0xff : 0;
        }

        boolean notFound() {
            return !ack() && (error() == NOT_FOUND || error() == FAIL_ERRNO && errno() == ERRNO_NOT_FOUND);
        }

        boolean exists() {
            return !ack() && (error() == EXISTS || error() == FAIL_ERRNO && errno() == ERRNO_EXISTS);
        }

        String why() {
            return switch (error()) {
                case FAIL_ERRNO -> "error " + errno();
                case EOF -> "end of file";
                case EXISTS -> "exists";
                case NOT_FOUND -> "not found";
                case 9 -> "protected";
                case 5 -> "busy";
                default -> "refused (" + error() + ")";
            };
        }
    }

    /** One entry of a folder: a file with its size, or a folder (size -1). */
    public record Entry(String name, boolean dir, long size) {
    }

    public MavFtp(MavSession fc) {
        this(fc, 1500);
    }

    MavFtp(MavSession fc, long timeoutMs) {
        this.fc = fc;
        this.timeoutMs = timeoutMs;
    }

    /** The folder's entries ("." and ".." left out); null: no such folder. */
    public List<Entry> list(String dir) throws IOException, InterruptedException {
        List<Entry> out = new ArrayList<>();
        byte[] path = path(dir);
        int offset = 0; // the board's count: every entry it sent, kept here or not
        while (true) {
            Reply r = request(LIST, 0, offset, path, 0);
            if (!r.ack()) {
                if (r.error() == EOF) return out;
                if (offset == 0 && r.notFound()) return null;
                throw new IOException("list " + dir + ": " + r.why());
            }
            int n = 0;
            for (String e : new String(r.data(), 0, Math.min(r.size(), r.data().length), StandardCharsets.US_ASCII).split("\0")) {
                if (e.isEmpty()) continue;
                n++;
                char kind = e.charAt(0);
                String rest = e.substring(1);
                if (kind == 'F') {
                    int tab = rest.indexOf('\t');
                    long size = -1;
                    try {
                        if (tab >= 0) size = Long.parseLong(rest.substring(tab + 1).trim());
                    } catch (NumberFormatException ignored) {
                        // size unknown
                    }
                    out.add(new Entry(tab >= 0 ? rest.substring(0, tab) : rest, false, size));
                } else if (kind == 'D' && !rest.equals(".") && !rest.equals("..")) {
                    out.add(new Entry(rest, true, -1));
                } // 'S': an entry the board skips
            }
            if (n == 0) return out;
            offset += n;
        }
    }

    /** The folder made; false: it was there already. */
    public boolean mkdir(String dir) throws IOException, InterruptedException {
        Reply r = request(MKDIR, 0, 0, path(dir), 0);
        if (r.ack()) return true;
        if (r.exists()) return false;
        throw new IOException("make " + dir + ": " + r.why());
    }

    /** The file removed; false: there was none. */
    public boolean remove(String file) throws IOException, InterruptedException {
        Reply r = request(REMOVE, 0, 0, path(file), 0);
        if (r.ack()) return true;
        if (r.notFound()) return false;
        throw new IOException("remove " + file + ": " + r.why());
    }

    /** The file written whole (made, or emptied first), {@link #DATA_MAX} bytes a message, each answered. */
    public void write(String file, byte[] content, Consumer<Integer> progress) throws IOException, InterruptedException {
        reset();
        Reply r = request(CREATE, 0, 0, path(file), 0);
        if (!r.ack()) throw new IOException("write " + file + ": " + r.why());
        int session = r.session();
        try {
            for (int off = 0; off < content.length; off += DATA_MAX) {
                int n = Math.min(DATA_MAX, content.length - off);
                byte[] chunk = java.util.Arrays.copyOfRange(content, off, off + n);
                Reply w = request(WRITE, session, off, chunk, 0);
                if (!w.ack()) throw new IOException("write " + file + " at " + off + ": " + w.why());
                if (progress != null) progress.accept(off + n);
            }
        } finally {
            terminate(session);
        }
    }

    /** The whole file; null: there is none. */
    public byte[] read(String file) throws IOException, InterruptedException {
        reset();
        Reply r = request(OPEN_RO, 0, 0, path(file), 0);
        if (!r.ack()) {
            if (r.notFound()) return null;
            throw new IOException("read " + file + ": " + r.why());
        }
        int session = r.session();
        long size = r.size() >= 4 ? (r.data()[0] & 0xffL) | (r.data()[1] & 0xffL) << 8 | (r.data()[2] & 0xffL) << 16 | (r.data()[3] & 0xffL) << 24 : -1;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            while (size < 0 || out.size() < size) {
                Reply d = request(READ, session, out.size(), new byte[0], DATA_MAX);
                if (!d.ack()) {
                    if (d.error() == EOF) break;
                    throw new IOException("read " + file + " at " + out.size() + ": " + d.why());
                }
                if (d.size() == 0) break;
                out.write(d.data(), 0, d.size());
            }
        } finally {
            terminate(session);
        }
        return out.toByteArray();
    }

    /** Every session this ground station had open on the board closed (a write cut off before left one open). */
    public void reset() throws IOException, InterruptedException {
        request(RESET, 0, 0, new byte[0], 0);
    }

    private void terminate(int session) throws IOException, InterruptedException {
        try {
            request(TERMINATE, session, 0, new byte[0], 0);
        } catch (IOException ignored) {
            // the next reset closes it
        }
    }

    private static byte[] path(String p) throws IOException {
        byte[] b = p.getBytes(StandardCharsets.US_ASCII);
        if (b.length == 0 || b.length >= DATA_MAX) throw new IOException("path " + p);
        return b;
    }

    /**
     * One request and its answer (the board answers with this sequence number + 1), asked again unchanged up to three
     * times. size: the data's length, or for READ the bytes wanted.
     */
    Reply request(int opcode, int session, long offset, byte[] data, int size) throws IOException, InterruptedException {
        int mySeq;
        synchronized (this) {
            mySeq = seq;
            seq = (seq + 2) & 0xffff;
        }
        int want = (mySeq + 1) & 0xffff;
        short[] payload = new short[251];
        payload[0] = (short) (mySeq & 0xff);
        payload[1] = (short) (mySeq >> 8 & 0xff);
        payload[2] = (short) (session & 0xff);
        payload[3] = (short) opcode;
        payload[4] = (short) (opcode == READ ? size : data.length);
        for (int i = 0; i < 4; i++) payload[8 + i] = (short) (offset >> (8 * i) & 0xff);
        for (int i = 0; i < data.length && i < DATA_MAX; i++) payload[12 + i] = (short) (data[i] & 0xff);
        Reply[] got = {null};
        Object lock = new Object();
        Consumer<MAVLinkPacket> l = p -> {
            if (p.msgid != MSG_ID) return;
            int fcId = fc.fcSysId();
            if (fcId > 0 && p.sysid != fcId) return;
            msg_file_transfer_protocol m = new msg_file_transfer_protocol(p);
            short[] pl = m.payload;
            int s = (pl[0] & 0xff) | (pl[1] & 0xff) << 8;
            if (s != want || (pl[5] & 0xff) != opcode) return;
            int n = pl[4] & 0xff;
            byte[] d = new byte[Math.min(n, DATA_MAX)];
            for (int i = 0; i < d.length; i++) d[i] = (byte) pl[12 + i];
            long off = (pl[8] & 0xffL) | (pl[9] & 0xffL) << 8 | (pl[10] & 0xffL) << 16 | (pl[11] & 0xffL) << 24;
            synchronized (lock) {
                got[0] = new Reply(pl[3] & 0xff, pl[5] & 0xff, pl[2] & 0xff, n, off, d);
                lock.notifyAll();
            }
        };
        fc.onPacket(l);
        try {
            int target = Math.max(1, fc.fcSysId());
            for (int attempt = 0; attempt < 3; attempt++) {
                fc.send(new msg_file_transfer_protocol((short) 0, (short) target, (short) TARGET_COMPONENT, payload.clone(),
                        MavSession.GCS_SYSID, MavSession.GCS_COMPID, true).pack());
                long end = de.droiddrone.pc.MonoClock.ms() + timeoutMs;
                synchronized (lock) {
                    while (got[0] == null) {
                        long left = end - de.droiddrone.pc.MonoClock.ms();
                        if (left <= 0) break;
                        lock.wait(left);
                    }
                    if (got[0] != null) return got[0];
                }
            }
            throw new IOException("no answer (FTP " + opcode + ")");
        } finally {
            fc.removePacketListener(l);
        }
    }
}
