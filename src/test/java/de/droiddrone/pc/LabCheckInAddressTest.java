package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot: "When a drone is put into overwatch, for 2 min the status is unknown until it reports again."
 * In the SITL lab an emulator phone's own packets (its sleep notice, its check-in hellos) reach the PC from 127.0.0.1 -
 * the emulator's NAT - while the PC knows it at its relay, 127.0.0.x. The log said "MobileRomeo checks in from 127.0.0.1
 * but is at 127.0.0.100 - left there": the notice that it sleeps was never filed, the PC never heard it take OVERWATCH,
 * and its check-ins got no answer ("Sleep check: no PC").
 */
class LabCheckInAddressTest {
    private static Names names() throws java.io.IOException {
        Names n = new Names(PcConfig.defaults(), null);
        n.seen(new Names.Reply(Names.Kind.PHONE, "MobileRomeo", "a phone", "2.3.0-pc.58"), "127.0.0.100", "");
        n.seen(new Names.Reply(Names.Kind.PHONE, "MobileAlpha", "a phone", "2.3.0-pc.58"), "100.64.0.5", "");
        return n;
    }

    private static byte[] checkIn(String name) {
        // a notice as the phone sends it (its keyed name and place after the status), for this name
        byte[] d = SleepNoticeTest.notice(90, 3, 5, 0, null);
        byte[] head = java.util.Arrays.copyOf(d, 8);
        de.droiddrone.common.FleetProtocol.Status status = new de.droiddrone.common.FleetProtocol.Status(90, false, 3, 2, 9, 250, 3, 5, 77);
        return de.droiddrone.common.FleetProtocol.hello(head, status, new de.droiddrone.common.FleetProtocol.Where(name, 2, 61.18, 11.37, 4),
                SleepNoticeTest.KEY);
    }

    @Test
    void anEmulatorPhonesCheckInIsFiledAtItsRelay() throws Exception {
        assertEquals("127.0.0.100", NameService.sleeperAddress("127.0.0.1", checkIn("MobileRomeo"), SleepNoticeTest.KEY, names()));
    }

    @Test
    void everythingElseIsFiledAsItCame() throws Exception {
        Names n = names();
        // a real phone: never from loopback
        assertEquals("100.64.0.9", NameService.sleeperAddress("100.64.0.9", checkIn("MobileRomeo"), SleepNoticeTest.KEY, n));
        // a phone the map has at a real address: not moved by a loopback packet
        assertEquals("127.0.0.1", NameService.sleeperAddress("127.0.0.1", checkIn("MobileAlpha"), SleepNoticeTest.KEY, n));
        // a name the map has not
        assertEquals("127.0.0.1", NameService.sleeperAddress("127.0.0.1", checkIn("MobileZulu"), SleepNoticeTest.KEY, n));
        // another key: its name not read
        assertEquals("127.0.0.1", NameService.sleeperAddress("127.0.0.1", checkIn("MobileRomeo"), "another key", n));
        // cut short: as it came
        assertEquals("127.0.0.1", NameService.sleeperAddress("127.0.0.1", new byte[8], SleepNoticeTest.KEY, n));
    }
}
