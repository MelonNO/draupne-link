package de.droiddrone.pc.gui;

import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.air.AirParams;
import de.droiddrone.pc.air.GroupLink;
import de.droiddrone.pc.air.V2;
import de.droiddrone.pc.air.Wedge;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The mirror's window sections (1.0.56): the FLEET cards, the map's drones and the observed marks survive the way. */
class MirrorCodecTest {
    @Test
    void theFleetListComesBackAsThePilotPcHasIt() {
        List<FleetCards.Card> cards = List.of(
                new FleetCards.Card("MobileZulu", true, MapView.Kind.OVERWATCH, "OVERWATCH", 3.74, 120_000, 63, false, 45_000, 2,
                        3_000, 3, 1, 9, 2, 1_700_000_000_000L, 85, FleetCards.NO_TEMP, "DEEP SLEEP", null),
                new FleetCards.Card("MobileYankee", false, MapView.Kind.ACTIVE, "CONNECTED", Double.NaN, -1, -1, true, -1, 0,
                        -1, -1, -1, -1, 0, 0, FleetCards.NO_TEMP, 41, null, "Connected: use the LINK card"));
        assertEquals(cards, MirrorCodec.cards(MirrorCodec.cards(cards)));
        assertEquals(List.of(), MirrorCodec.cards(MirrorCodec.cards((List<FleetCards.Card>) null)));
        assertNull(MirrorCodec.cards(new byte[]{0, 5, 1}), "broken bytes read as nothing");
    }

    @Test
    void theMapsDronesComeBackAsThePilotPcDrawsThem() {
        List<MapView.NetDrone> drones = List.of(
                new MapView.NetDrone("MobileZulu", 59.91, 10.75, "OVERWATCH - LISTENING", MapView.Kind.OVERWATCH, false, null),
                new MapView.NetDrone("MobileX-ray", 59.92, 10.76, "FLOWN BY PilotPC", MapView.Kind.ACTIVE, true, "PilotPC"));
        assertEquals(drones, MirrorCodec.drones(MirrorCodec.drones(drones)));
    }

    @Test
    void theObservedMarksComeBackWithTheirCones() {
        List<MapView.Observed> marks = List.of(new MapView.Observed(1, new Color(0x4fc3f7), 59.9, 10.7, 45, true,
                List.of(new double[]{59.91, 10.71}, new double[]{59.92, 10.72}), false, true, true));
        List<MapView.Observed> back = MirrorCodec.observed(MirrorCodec.observed(marks));
        assertEquals(1, back.size());
        MapView.Observed o = back.get(0);
        assertEquals(1, o.tile());
        assertEquals(new Color(0x4fc3f7), o.colour());
        assertEquals(45, o.headingDeg());
        assertTrue(o.approximate() && o.selected() && o.motion());
        assertArrayEquals(new double[]{59.92, 10.72}, o.cone().get(1));
    }

    static final double LAT = 59.91, LON = 10.75;

    /** A wedge of this many followers pointing this way, as GroupLink draws it (its hull turned round the centre). */
    static GroupLink.Picture wedge(int followers, double headingDeg) {
        AirParams p = AirParams.defaults();
        List<double[]> hull = new ArrayList<>();
        for (V2 v : new Wedge(p).hull(followers)) {
            V2 at = Wedge.toWorld(v, headingDeg);
            hull.add(GeoLocal.offset(LAT, LON, at.e(), at.n()));
        }
        return new GroupLink.Picture(LAT, LON, headingDeg, hull, p.keepOutM(), p.leashM(), p.floorM(), followers, "Lead");
    }

    /** 2026-11-25 WEDGE: the group's new format - the heading and the hull - comes back as the pilot PC has it. */
    @Test
    void theWedgeComesBackWithItsHeadingAndHull() {
        GroupLink.Picture p = wedge(6, 135);
        GroupLink.Picture back = MirrorCodec.group(MirrorCodec.group(p));
        assertNotNull(back);
        assertEquals(135, back.headingDeg());
        assertEquals(p.keepOutM(), back.keepOutM());
        assertEquals(p.leashM(), back.leashM());
        assertEquals(p.floorM(), back.floorM());
        assertEquals(6, back.followers());
        assertEquals("Lead", back.lead());
        assertEquals(p.hull().size(), back.hull().size());
        for (int i = 0; i < p.hull().size(); i++) assertArrayEquals(p.hull().get(i), back.hull().get(i));
        // cut anywhere inside: nothing, never half a group
        byte[] all = MirrorCodec.group(p);
        for (int cut = 1; cut < all.length; cut++) {
            GroupLink.Picture part = MirrorCodec.group(java.util.Arrays.copyOf(all, cut));
            assertTrue(part == null || part.hull().size() == 4, "cut at " + cut + ": none, or the old square at the old end");
        }
    }

    /**
     * 2026-11-25 WEDGE: a spectator from before the wedge reads the new bytes its own way (the reader below is its
     * code): it stops at the old end, never crashes, and draws a square round the whole wedge with the keep-out and
     * leash as far out as the pilot PC's.
     */
    @Test
    void anOlderSpectatorDrawsASquareRoundTheWedge() throws IOException {
        GroupLink.Picture p = wedge(8, 30);
        OldPicture old = oldReader(MirrorCodec.group(p));
        assertNotNull(old);
        assertEquals(0, old.cells, "no cells to draw");
        assertEquals(0, old.shafts, "no shafts to draw");
        for (V2 v : p.hullLocal()) assertTrue(Math.max(Math.abs(v.e()), Math.abs(v.n())) <= old.edgeHalf + 1e-6, "the square holds " + v);
        assertEquals(p.keepOutM(), old.keepOutHalf - old.edgeHalf, 1e-9);
        assertEquals(p.leashM(), old.leashHalf - old.edgeHalf, 1e-9);
        assertEquals(8, old.followers);
        assertEquals("Lead", old.lead);
        assertTrue(old.leftOver > 0, "the wedge after the old end, unread");
    }

    /** 2026-11-25 WEDGE: an older pilot PC's group (no format after the old end) reads as its square, its zones as they were. */
    @Test
    void anOlderPilotPcsGroupReadsAsItsSquare() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(b);
        out.writeBoolean(true);
        out.writeDouble(LAT);
        out.writeDouble(LON);
        out.writeShort(1); // a cell
        out.writeDouble(LAT + 0.0002);
        out.writeDouble(LON);
        out.writeShort(0); // no shafts
        out.writeDouble(56); // edge, keep-out and leash half widths from the centre
        out.writeDouble(76);
        out.writeDouble(126);
        out.writeDouble(10);
        out.writeDouble(40);
        out.writeInt(8);
        out.writeUTF("Lead");
        GroupLink.Picture g = MirrorCodec.group(b.toByteArray());
        assertNotNull(g);
        assertEquals(0, g.headingDeg());
        assertEquals(4, g.hull().size(), "its square's corners");
        assertEquals(20, g.keepOutM(), 1e-9);
        assertEquals(70, g.leashM(), 1e-9);
        assertEquals(-56, g.outsideM(LAT, LON), 0.01, "its centre 56 m inside the edge");
        double[] east = GeoLocal.offset(LAT, LON, 66, 0);
        assertEquals(10, g.outsideM(east[0], east[1]), 0.01, "10 m past the east edge");
        assertEquals(40, g.floorM());
        assertEquals(8, g.followers());
    }

    record OldPicture(int cells, int shafts, double edgeHalf, double keepOutHalf, double leashHalf, double floor, int followers,
                      String lead, int leftOver) {}

    /** The group's reader before 2026-11-25 (MirrorCodec.group as it was), its fields as read. */
    private static OldPicture oldReader(byte[] d) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(d));
        if (!in.readBoolean()) return null;
        in.readDouble();
        in.readDouble();
        int[] counts = new int[2];
        for (int k = 0; k < 2; k++) {
            counts[k] = in.readUnsignedShort();
            for (int i = 0; i < counts[k]; i++) {
                in.readDouble();
                in.readDouble();
            }
        }
        double edge = in.readDouble(), keepOut = in.readDouble(), leash = in.readDouble();
        in.readDouble();
        double floor = in.readDouble();
        int followers = in.readInt();
        String lead = in.readUTF();
        return new OldPicture(counts[0], counts[1], edge, keepOut, leash, floor, followers, lead, in.available());
    }
}
