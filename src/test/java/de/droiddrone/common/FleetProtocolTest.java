package de.droiddrone.common;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.Names;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** FLEET MANAGEMENT's wire (1.0.52, phone pc.40): the request, the status block, and where the PC reads it. */
class FleetProtocolTest {
    private static final String KEY = "k3y";

    @Test
    void aRequestGoesAndComesBackWithItsKeyOnly() {
        byte[] p = FleetProtocol.request(KEY, new FleetProtocol.Request(0x12345678, 3, SleepCheck.ALWAYS, 2, 1, 0x0badcafe, 8888));
        FleetProtocol.Request r = FleetProtocol.parseRequest(p, p.length, KEY);
        assertNotNull(r);
        assertEquals(0x12345678, r.token);
        assertEquals(3, r.mode);
        assertEquals(SleepCheck.ALWAYS, r.intervalMin);
        assertEquals(2, r.sensitivity);
        assertEquals(1, r.flags);
        assertEquals(0x0badcafe, r.owToken);
        assertEquals(8888, r.pcPort);
        assertNull(FleetProtocol.parseRequest(p, p.length, "other"), "another key: dropped");
        assertNull(FleetProtocol.parseRequest(p, p.length - 3, KEY), "cut short: dropped");
        byte[] normal = FleetProtocol.request(KEY, new FleetProtocol.Request(1, 0, 5, 0, 0, 0, 8888));
        assertNull(FleetProtocol.parseRequest(normal, normal.length, KEY), "mode 0 isn't a fleet mode (WAKE connects)");
    }

    /**
     * 2026-11-25 (test day, AG-POWER): OVERWATCH from FLEET carried no detection areas - the phone keeps them in memory
     * only, from its last link with a PC: a phone app started anew, or one this PC never flew, watched the motion the
     * pilot had boxed out (a flag, a road) and called all night. Now mode 3 carries the drone's areas after pcPort, as
     * the link's OVERWATCH does; an older phone stops reading at pcPort, an older PC's request has none (null: kept).
     */
    @Test
    void overwatchFromTheFleetCarriesTheDronesDetectionAreas() {
        DetectionAreas areas = DetectionAreas.parse("0.1,0.1,0.3,0.2,off;0.5,0.6,0.2,0.2,high");
        byte[] p = FleetProtocol.request(KEY, new FleetProtocol.Request(7, 3, 5, 2, 0, 99, 9000, areas));
        FleetProtocol.Request r = FleetProtocol.parseRequest(p, p.length, KEY);
        assertNotNull(r);
        assertEquals(areas, r.areas, "the drone's areas");
        assertEquals(9000, r.pcPort, "what an older phone reads stays where it was");
        byte[] none = FleetProtocol.request(KEY, new FleetProtocol.Request(8, 3, 5, 2, 0, 99, 9000, DetectionAreas.NONE));
        assertEquals(DetectionAreas.NONE, FleetProtocol.parseRequest(none, none.length, KEY).areas, "none set on the PC: none on the phone");
        byte[] older = FleetProtocol.request(KEY, new FleetProtocol.Request(9, 3, 5, 2, 0, 99, 9000));
        assertNull(FleetProtocol.parseRequest(older, older.length, KEY).areas, "an older PC's: none said - the phone keeps its own");
        byte[] deep = FleetProtocol.request(KEY, new FleetProtocol.Request(10, 2, 5, 0, 0, 0, 9000, areas));
        assertEquals(FleetProtocol.request(KEY, new FleetProtocol.Request(10, 2, 5, 0, 0, 0, 9000)).length, deep.length, "deep sleep carries none");
        assertNull(FleetProtocol.parseRequest(deep, deep.length, KEY).areas);
    }

    @Test
    void theStatusKeepsWhatIsKnownAndSaysWhatIsNot() {
        FleetProtocol.Status s = new FleetProtocol.Status(88, true, 3, 1, 14, 312, 2, 5, 77);
        byte[] b = s.bytes();
        assertEquals(14, b.length);
        FleetProtocol.Status r = FleetProtocol.Status.read(b, 0, b.length);
        assertEquals(88, r.batteryPercent);
        assertTrue(r.charging);
        assertEquals(3, r.signal);
        assertEquals(1, r.gpsFix);
        assertEquals(14, r.sats);
        assertEquals(312, r.batteryTempDeci);
        assertEquals(2, r.mode);
        assertEquals(5, r.intervalMin);
        assertEquals(77, r.token);

        FleetProtocol.Status none = new FleetProtocol.Status(-1, false, -1, -1, -1, FleetProtocol.TEMP_UNKNOWN, -1, 0, 0);
        FleetProtocol.Status n = FleetProtocol.Status.read(none.bytes(), 0, 14);
        assertEquals(FleetProtocol.UNKNOWN, n.batteryPercent);
        assertEquals(FleetProtocol.UNKNOWN, n.signal);
        assertEquals(FleetProtocol.UNKNOWN, n.sats);
        assertFalse(n.tempKnown());
        assertNull(FleetProtocol.Status.read(none.bytes(), 0, 10), "cut short: none");
    }

    @Test
    void pcBuildIsReadFromTheVersion() {
        assertEquals(40, FleetProtocol.pcBuild("2.3.0-pc.40"));
        assertEquals(39, FleetProtocol.pcBuild("2.3.0-pc.39"));
        assertEquals(-1, FleetProtocol.pcBuild("2.3.0"));
        assertEquals(-1, FleetProtocol.pcBuild(null));
    }

    /** The name reply as a pc.40 phone builds it: name, position block, power byte, then the status. */
    private static byte[] reply(boolean withFix, boolean withStatus) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(Names.NAME_REPLY);
        out.writeUTF(KEY);
        out.writeByte(0);
        out.writeUTF("MobileAlpha");
        out.writeUTF("phone");
        out.writeUTF("2.3.0-pc.40");
        out.writeByte(1);
        out.writeByte(withFix ? 1 : 0);
        out.writeInt(599_000_000);
        out.writeInt(105_000_000);
        out.writeShort(3);
        out.writeByte(0);
        out.writeByte(0);
        out.writeByte(0);
        out.writeByte(3); // overwatch
        if (withStatus) new FleetProtocol.Status(51, false, 2, 0, 5, 280, 3, 2, 99).writeTo(out);
        return bytes.toByteArray();
    }

    /**
     * 2026-11-24 ("the arrow points the wrong direction unless piloted"): a newer phone adds its FC's heading and mode
     * after the status; the PC reads them into the position; an older reply (none) leaves them unknown.
     */
    @Test
    void theNameReplyCarriesTheDronesHeadingAndMode() throws Exception {
        byte[] plain = reply(true, true);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(plain);
        new FleetProtocol.Flight(212.5, 6).writeTo(new DataOutputStream(bytes));
        byte[] d = bytes.toByteArray();
        Names.Reply r = Names.parseReply(d, d.length, KEY);
        assertEquals(212.5, r.position().headingDeg(), 0.05, "its FC's heading");
        assertEquals(6, r.position().arduMode(), "RTL");
        assertEquals(51, r.status().batteryPercent, "the status as before");
        r = Names.parseReply(plain, plain.length, KEY);
        assertTrue(Double.isNaN(r.position().headingDeg()), "an older phone: no heading");
        assertEquals(-1, r.position().arduMode());
    }

    /**
     * Q-2 (2026-11-25, the pilot): a drone its pilot left on purpose in the air says so in its name reply's flight block
     * (UNATTENDED; SENT_HOME once its phone sent it home) - the PCs' map says UNATTENDED. An older phone's block has no
     * flags byte: not unattended.
     */
    @Test
    void theNameReplySaysADroneLeftOnPurposeIsUnattended() throws Exception {
        byte[] plain = reply(true, true);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(plain);
        new FleetProtocol.Flight(212.5, 5, FleetProtocol.Flight.UNATTENDED).writeTo(new DataOutputStream(bytes));
        byte[] d = bytes.toByteArray();
        Names.Reply r = Names.parseReply(d, d.length, KEY);
        assertTrue(r.position().unattended());
        assertFalse(r.position().sentHome());
        assertEquals(5, r.position().arduMode(), "the mode as before");

        bytes.reset();
        bytes.write(plain);
        new FleetProtocol.Flight(212.5, 6, FleetProtocol.Flight.UNATTENDED | FleetProtocol.Flight.SENT_HOME).writeTo(new DataOutputStream(bytes));
        d = bytes.toByteArray();
        r = Names.parseReply(d, d.length, KEY);
        assertTrue(r.position().sentHome());

        bytes.reset();
        bytes.write(plain);
        DataOutputStream out = new DataOutputStream(bytes); // an older phone: the block without its flags
        out.writeByte(FleetProtocol.FLIGHT_BLOCK);
        out.writeShort(2125);
        out.writeByte(5);
        d = bytes.toByteArray();
        r = Names.parseReply(d, d.length, KEY);
        assertEquals(212.5, r.position().headingDeg(), 0.05);
        assertFalse(r.position().unattended());
    }

    @Test
    void theNameReplyCarriesTheStatusAfterThePowerByteFixOrNot() throws Exception {
        byte[] d = reply(true, true);
        Names.Reply r = Names.parseReply(d, d.length, KEY);
        assertNotNull(r.position());
        assertEquals(3, r.powerMode());
        assertNotNull(r.status());
        assertEquals(51, r.status().batteryPercent);
        assertEquals(99, r.status().token);

        d = reply(false, true);
        r = Names.parseReply(d, d.length, KEY);
        assertNull(r.position(), "no fix: no position");
        assertEquals(3, r.powerMode(), "the power byte all the same");
        assertNotNull(r.status(), "and the status");

        d = reply(true, false);
        r = Names.parseReply(d, d.length, KEY);
        assertNull(r.status(), "a pc.39 phone: no status");
        assertEquals(3, r.powerMode());
    }

    @Test
    void theSleepHelloCarriesItAfterTheFloorReason() {
        byte[] status = new FleetProtocol.Status(40, false, 1, -1, -1, 250, 2, 1, 5).bytes();
        byte[] d = new byte[8 + status.length];
        d[0] = ControlLink.SLEEP_HELLO;
        d[1] = 40;
        d[3] = 1;
        System.arraycopy(status, 0, d, 8, status.length);
        ControlLink.SleepHello h = ControlLink.SleepHello.read(d, d.length, 1000);
        assertEquals(40, h.batteryPercent());
        assertNotNull(h.status());
        assertEquals(5, h.status().token);
        assertEquals(250, h.status().batteryTempDeci);
        assertNull(ControlLink.SleepHello.read(d, 8, 1000).status(), "a pc.39 hello: none");
    }
}
