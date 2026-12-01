package de.droiddrone.rover.pi;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.rover.RoverWire;

import java.lang.reflect.Field;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;

/**
 * The rover-aware PC's hello (ROVER_SET SET_HELLO) from the PC's own link socket - the PC's rover support (another
 * part) sends it from ControlLink; this tree's ControlLink doesn't yet, so the tests send it through its socket.
 */
final class PcHello {
    private PcHello() {}

    static void say(ControlLink pc, RoverPi pi) throws Exception {
        Field f = ControlLink.class.getDeclaredField("socket");
        f.setAccessible(true);
        InetSocketAddress to = new InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), pi.link().localPort());
        for (int i = 0; i < 50 && !pi.link().roverAware(); i++) {
            DatagramSocket s = (DatagramSocket) f.get(pc);
            byte[] p = new RoverWire.Set(2000 + i, RoverWire.SET_HELLO, RoverWire.VERSION).encode();
            byte[] d = new byte[p.length + 1];
            d[0] = RoverWire.ROVER_SET;
            System.arraycopy(p, 0, d, 1, p.length);
            if (s != null) s.send(new DatagramPacket(d, d.length, to));
            Thread.sleep(100);
        }
        if (!pi.link().roverAware()) throw new AssertionError("the hello was not taken");
    }
}
