package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover work (2026-12-01): a rover's Pi answers the name service as kind 2 (RoverAlpha ...). A PC from before drops a
 * reply of a kind it doesn't know - this PC does the same for any kind past 2.
 */
class NamesRoverTest {
    /** The kind byte of a reply with the key "DD": [0x74][len u16]["DD"][kind]. */
    private static final int KIND_AT = 5;

    @Test
    void aRoverReplyRoundTrips() {
        byte[] r = Names.reply("DD", Names.Kind.ROVER, "RoverAlpha", "Raspberry Pi 5", "2.3.0-pc.66-rover.1");
        assertEquals(2, r[KIND_AT], "kind byte 2 on the wire");
        Names.Reply reply = Names.parseReply(r, r.length, "DD");
        assertNotNull(reply);
        assertEquals(Names.Kind.ROVER, reply.kind());
        assertEquals("RoverAlpha", reply.name());
        assertEquals("2.3.0-pc.66-rover.1", reply.version());
        assertNull(reply.stanag());
    }

    @Test
    void phoneAndPcRepliesAreUnchanged() {
        assertEquals(0, Names.reply("DD", Names.Kind.PHONE, "MobileAlpha", "d", "v")[KIND_AT]);
        assertEquals(1, Names.reply("DD", Names.Kind.PC, "PCAlpha", "d", "v")[KIND_AT]);
        assertEquals(Names.Kind.PHONE, Names.Kind.ofWire(0));
        assertEquals(Names.Kind.PC, Names.Kind.ofWire(1));
        assertEquals(Names.Kind.ROVER, Names.Kind.ofWire(2));
    }

    @Test
    void anUnknownKindIsDropped() {
        byte[] r = Names.reply("DD", Names.Kind.ROVER, "RoverAlpha", "Pi", "v");
        r[KIND_AT] = 3; // a kind from a newer far end
        assertNull(Names.parseReply(r, r.length, "DD"), "never filed");
        assertNull(Names.Kind.ofWire(3));
        assertNull(Names.Kind.ofWire(255));
    }

    @Test
    void aRoverNameMustBeARoversName() {
        byte[] r = Names.reply("DD", Names.Kind.ROVER, "MobileAlpha", "Pi", "v");
        assertNull(Names.parseReply(r, r.length, "DD"), "a phone's name under the rover kind");
        byte[] unnamed = Names.reply("DD", Names.Kind.ROVER, "", "Pi", "v");
        Names.Reply u = Names.parseReply(unnamed, unnamed.length, "DD");
        assertNotNull(u, "no name yet: filed for the master to see");
        assertEquals(Names.Kind.ROVER, u.kind());
    }

    @Test
    void theNameTellsTheKind() {
        assertEquals(Names.Kind.ROVER, Names.kindOf("RoverAlpha"));
        assertEquals(Names.Kind.PHONE, Names.kindOf("MobileAlpha"));
        assertEquals(Names.Kind.PC, Names.kindOf("PCAlpha"));
        assertEquals(25, Names.letterOf("RoverZulu"));
        assertTrue(Names.isValidName("RoverBravo", Names.Kind.ROVER));
        assertFalse(Names.isValidName("RoverBravo", Names.Kind.PHONE));
        assertEquals("RoverCharlie", Names.Kind.ROVER.name(2));
        assertTrue(Names.Kind.ROVER.vehicle() && Names.Kind.PHONE.vehicle() && !Names.Kind.PC.vehicle());
    }

    @Test
    void aRoverIsKeptInTheMapAsARover() {
        Names.Entry e = new Names.Entry("RoverAlpha", Names.Kind.ROVER, "", "Pi", "", "2.3.0-pc.66-rover.1", 123, true);
        Names.Entry back = Names.parse("RoverAlpha", Names.format(e));
        assertNotNull(back);
        assertEquals(Names.Kind.ROVER, back.kind());
        Names names = new Names(null, null);
        names.seen(new Names.Reply(Names.Kind.ROVER, "RoverAlpha", "Pi", "v"), "", "");
        assertEquals(1, names.list(Names.Kind.ROVER).size());
        assertEquals(0, names.list(Names.Kind.PHONE).size());
        assertEquals("RoverBravo", names.firstFree(Names.Kind.ROVER, java.util.List.of()));
    }
}
