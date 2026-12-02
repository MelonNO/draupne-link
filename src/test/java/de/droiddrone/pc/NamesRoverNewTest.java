package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover work, the review round (2026-12-02): a rover with no name configured or stored answers as "RoverNew" (with ""
 * it was invisible on the real tailnet). It is a rover's name like any Rover*: filed, connectable, renamed to a lettered
 * Rover name only; the master names it with the next free Rover letter (NameService).
 */
class NamesRoverNewTest {
    @Test
    void roverNewIsARoversName() {
        assertEquals(Names.Kind.ROVER, Names.kindOf("RoverNew"));
        assertTrue(Names.isValidName("RoverNew", Names.Kind.ROVER));
        assertFalse(Names.isValidName("RoverNew", Names.Kind.PHONE));
        assertFalse(Names.isValidName("MobileNew", Names.Kind.PHONE), "only the rover's placeholder");
        assertEquals(-1, Names.letterOf("RoverNew"), "no letter: never taken for RoverAlpha ...");
        assertTrue(Names.unnamedRover("RoverNew"));
        assertFalse(Names.unnamedRover("RoverAlpha"));
    }

    @Test
    void itsReplyIsFiledAndItIsRenamedToALetteredRoverName() {
        byte[] r = Names.reply("DD", Names.Kind.ROVER, "RoverNew", "Pi", "2.3.0-pc.66-rover.1");
        Names.Reply reply = Names.parseReply(r, r.length, "DD");
        assertNotNull(reply, "filed, not dropped");
        assertEquals("RoverNew", reply.name());
        Names names = new Names(null, null);
        names.seen(reply, "", "");
        assertEquals(1, names.list(Names.Kind.ROVER).size(), "listed with the rovers: connectable");
        assertEquals("RoverAlpha", names.firstFree(Names.Kind.ROVER, java.util.List.of()), "the next free lettered name");
        assertFalse(names.rename("RoverNew", "MobileAlpha"), "a rover's name stays a rover's");
        assertTrue(names.rename("RoverNew", "RoverAlpha"));
        assertEquals(Names.Kind.ROVER, names.get("RoverAlpha").kind());
        byte[] a = Names.assign("DD", "RoverAlpha");
        assertEquals(Names.NAME_ASSIGN, a[0]);
    }
}
