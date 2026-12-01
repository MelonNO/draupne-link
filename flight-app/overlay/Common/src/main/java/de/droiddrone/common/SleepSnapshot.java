/*
 *  This file is part of DRAUPNE Flight, based on DroidDrone.
 *
 *  DroidDrone is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  DroidDrone is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with DroidDrone.  If not, see <https://www.gnu.org/licenses/>.
 */

package de.droiddrone.common;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/**
 * 2026-11-25 (the pilot: "in each check in for when a drone is in deep sleep and overwatch, have the drone also upload a
 * image from the camera taken every 30min ... shown in the picture shown when hovering above a drone in the map"): a
 * sleeping phone's camera picture for the PCs' map.
 * <ul>
 * <li>The phone keeps one small JPEG (the motion detection's picture, about 320x180: 10-20 KB), taken again when the
 * last try is {@link #MAX_AGE_MS} old - in overwatch from the pictures its camera gives the detection anyway, in deep
 * sleep with the camera opened for it at a check-in. A sleep that begins drops the one before: the drone may have
 * flown somewhere else since.</li>
 * <li>Each check-in (SLEEP_HELLO) says which one it has, in {@link #BLOCK} after the Where block (and after the sleep
 * notice's, where there is one): {@code [0x53][id i64][age s u32][size u32]}. The id is the phone's wall time when it
 * was taken (only told apart, never compared with a clock: the age says how old it is). An older PC stops reading
 * before it.</li>
 * <li>A PC that hasn't that one asks for it with {@link #GET} {@code [0x57][key UTF][id i64]}, ahead of its answer and
 * with no "sleep on" behind it (the window's next hello gets that), and the phone sends it to the asker in pieces of at
 * most {@link #PIECE_BYTES}: {@link #PIECE} {@code [0x59][id i64][size u32][offset u32][bytes]}. A piece lost: the
 * next hello is answered with GET again.</li>
 * </ul>
 * So a picture travels once to each PC that wants it, and only on its asking: an older PC never asks, an older phone
 * never says it has one. Pure, Java 11 (the phone app's level): both apps use it, the PC's tests check it.
 */
public final class SleepSnapshot {
    public static final byte GET = PacketIds.SNAPSHOT_GET, PIECE = PacketIds.SNAPSHOT_PIECE;
    /** The check-in's block: 'S'. */
    public static final int BLOCK = 0x53;
    static final int BLOCK_BYTES = 17;
    /** The pilot's 30 min: a new picture when the last try is this old. */
    public static final long MAX_AGE_MS = 30 * 60_000L;
    /**
     * A check-in this much early still counts: deep sleep tries at its check-ins, and one that came a second earlier
     * than the one 30 min before would have put the next picture a whole check interval later (35 min at 5 min).
     */
    public static final long EARLY_MS = 30_000;
    /**
     * A camera just opened gives its first pictures too dark or washed out while it finds its exposure: the picture is
     * taken this long after its first one.
     */
    public static final long SETTLE_MS = 1500;
    /** Deep sleep: the camera opened for the picture is closed again after this at the latest, picture or not. */
    public static final long CAPTURE_MAX_MS = 6000;
    /**
     * JPEG qualities tried in turn until the picture is {@link #MAX_BYTES} or less (a 320x180 picture comes to about
     * 8-15 KB at the first): modest - the PC's network to a fleet in the air may be held to 32 KB/s (NetBudget).
     */
    public static final int[] QUALITIES = {70, 55, 40};
    public static final int MAX_BYTES = 20 * 1024;
    /** A piece's bytes: a datagram stays under the link's 1100 (and the PCs' 1200 byte receive buffers). */
    public static final int PIECE_BYTES = 1024;
    static final int PIECE_HEADER = 17;
    /** A picture said to be bigger than this is not taken (the phone makes none near it). */
    public static final int MAX_TOTAL = 64 * 1024;
    /** No try since the sleep began. */
    public static final long NEVER = Long.MIN_VALUE;

    private SleepSnapshot() {
    }

    /** Whether a picture is to be taken now: none tried since the sleep began, or the last try is MAX_AGE_MS old. */
    public static boolean due(long triedAt, long now) {
        return triedAt == NEVER || now - triedAt >= MAX_AGE_MS - EARLY_MS;
    }

    /** A picture of this many bytes is kept (made at the last quality, it may still be over MAX_BYTES). */
    public static boolean keeps(int bytes) {
        return bytes > 0 && bytes <= MAX_TOTAL;
    }

    // ------------------------------------------------------------------ the check-in's block

    /** The block a check-in carries for this picture (after its Where block). */
    public static byte[] block(long id, long ageS, int size) {
        byte[] b = new byte[BLOCK_BYTES];
        b[0] = (byte) BLOCK;
        for (int i = 0; i < 8; i++) b[1 + i] = (byte) (id >>> (56 - 8 * i));
        Bytes.putInt(b, 9, (int) Math.max(0, Math.min(0xffffffffL, ageS)));
        Bytes.putInt(b, 13, size);
        return b;
    }

    /** What a check-in says of its phone's picture: whose (its Where block's name), which, how old, how big. */
    public static final class Said {
        public final String name;
        public final long id, ageS;
        public final int size;

        public Said(String name, long id, long ageS, int size) {
            this.name = name;
            this.id = id;
            this.ageS = ageS;
            this.size = size;
        }
    }

    /**
     * The picture a check-in d (len bytes, this key) says its phone has, or null: none said (an older phone, none
     * taken yet), no Where block, another key.
     */
    public static Said read(byte[] d, int len, String key) {
        int at = 8 + FleetProtocol.STATUS_BYTES;
        if (d == null || key == null || len <= at || len > d.length) return null;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(d, at, len - at))) {
            if (in.readUnsignedByte() != FleetProtocol.WHERE_VERSION || !in.readUTF().equals(key)) return null;
            String name = in.readUTF();
            in.readUnsignedByte(); // the Where block's place: source, lat, lon, age
            in.readInt();
            in.readInt();
            in.readUnsignedShort();
            if (in.available() < BLOCK_BYTES) return null;
            int b = in.readUnsignedByte();
            if (b != BLOCK && (d[6] & OverwatchProtocol.HELLO_NOTICE) != 0 && b == FleetProtocol.Notice.VERSION) {
                in.skipBytes(9); // the sleep notice's block first: [version][i16][u8][u8][u8][i32]
                if (in.available() < BLOCK_BYTES) return null;
                b = in.readUnsignedByte();
            }
            if (b != BLOCK) return null;
            long id = in.readLong();
            long ageS = in.readInt() & 0xffffffffL;
            int size = in.readInt();
            if (id == 0 || name.isEmpty() || size <= 0 || size > MAX_TOTAL) return null;
            return new Said(name, id, ageS, size);
        } catch (IOException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ the PC's ask

    public static byte[] get(String key, long id) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(32);
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeByte(GET);
            out.writeUTF(key);
            out.writeLong(id);
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The id a GET with this key asks for, or 0: not one, another key, cut short. */
    public static long readGet(byte[] d, int len, String key) {
        if (d == null || key == null || len < 1 || len > d.length || d[0] != GET) return 0;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(d, 1, len - 1))) {
            if (!in.readUTF().equals(key)) return 0;
            return in.readLong();
        } catch (IOException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ the pieces

    /** The picture cut into datagrams of PIECE_BYTES at most. */
    public static List<byte[]> pieces(long id, byte[] jpeg) {
        List<byte[]> out = new ArrayList<>(jpeg.length / PIECE_BYTES + 1);
        int offset = 0;
        do {
            int n = Math.min(PIECE_BYTES, jpeg.length - offset);
            byte[] p = new byte[PIECE_HEADER + n];
            p[0] = PIECE;
            for (int i = 0; i < 8; i++) p[1 + i] = (byte) (id >>> (56 - 8 * i));
            Bytes.putInt(p, 9, jpeg.length);
            Bytes.putInt(p, 13, offset);
            System.arraycopy(jpeg, offset, p, PIECE_HEADER, n);
            out.add(p);
            offset += n;
        } while (offset < jpeg.length);
        return out;
    }

    /** One piece as it came (its bytes are d's, not copied). */
    public static final class Piece {
        public final long id;
        public final int total, offset;
        public final byte[] data;
        public final int from, length;

        Piece(long id, int total, int offset, byte[] data, int from, int length) {
            this.id = id;
            this.total = total;
            this.offset = offset;
            this.data = data;
            this.from = from;
            this.length = length;
        }
    }

    /** Whether this datagram is a piece (the PCs' receive threads hand it on as it is). */
    public static boolean isPiece(byte[] d, int len) {
        return d != null && len >= PIECE_HEADER && d[0] == PIECE;
    }

    /** @return the piece, or null: not one, or one that can't be in a picture (its place or size off) */
    public static Piece readPiece(byte[] d, int len) {
        if (!isPiece(d, len) || len > d.length) return null;
        long id = 0;
        for (int i = 0; i < 8; i++) id = (id << 8) | (d[1 + i] & 0xff);
        int total = Bytes.readInt(d, 9), offset = Bytes.readInt(d, 13), n = len - PIECE_HEADER;
        if (id == 0 || total <= 0 || total > MAX_TOTAL || offset < 0 || offset % PIECE_BYTES != 0) return null;
        if (n != Math.min(PIECE_BYTES, total - offset) || n <= 0) return null;
        return new Piece(id, total, offset, d, PIECE_HEADER, n);
    }

    /** One picture coming in pieces (the PC): any order, a piece twice is no harm. */
    public static final class Assembly {
        public final long id;
        private final byte[] bytes;
        private final BitSet have;
        private final int count;

        public Assembly(long id, int total) {
            this.id = id;
            this.bytes = new byte[total];
            this.count = (total + PIECE_BYTES - 1) / PIECE_BYTES;
            this.have = new BitSet(count);
        }

        public int total() {
            return bytes.length;
        }

        /** @return true when this piece made it whole (false: still missing some, or not one of this picture) */
        public boolean add(Piece p) {
            if (p == null || p.id != id || p.total != bytes.length) return false;
            int i = p.offset / PIECE_BYTES;
            if (have.get(i)) return false;
            System.arraycopy(p.data, p.from, bytes, p.offset, p.length);
            have.set(i);
            return whole();
        }

        public boolean whole() {
            return have.cardinality() == count;
        }

        /** The picture's bytes (whole only when {@link #whole}). */
        public byte[] bytes() {
            return bytes;
        }
    }

    /** A JPEG's first and last marker are there (no decode: the PC's link threads check it). */
    public static boolean looksLikeJpeg(byte[] b) {
        return b != null && b.length >= 4 && (b[0] & 0xff) == 0xFF && (b[1] & 0xff) == 0xD8
                && (b[b.length - 2] & 0xff) == 0xFF && (b[b.length - 1] & 0xff) == 0xD9;
    }
}
