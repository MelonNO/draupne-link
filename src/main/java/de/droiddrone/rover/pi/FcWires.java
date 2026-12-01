package de.droiddrone.rover.pi;

import de.droiddrone.pc.setup.ardu.MavSession;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;

/**
 * The wires to the Pixhawk, from the --fc option:
 * <ul>
 *   <li>{@code serial:<device>[:baud]} - the Pixhawk on the Pi's USB (MAVLink 2 on SERIAL0, 115200 by default). Name
 *       it by its stable path, e.g. {@code serial:/dev/serial/by-id/usb-...-if00}: the Pixhawk shows two USB
 *       interfaces (MAVLink and SLCAN) and ttyACM numbers can swap at a reboot.</li>
 *   <li>{@code udp:<listenPort>} - a simulator sending to this port (answered at the address it last came from).</li>
 *   <li>{@code tcp:<host>:<port>} - a simulator's serial0 (ArduPilot SITL listens on TCP 5760).</li>
 * </ul>
 * Each wire opens itself again after it is lost (a Pixhawk rebooted, a simulator restarted), once a second: a read in
 * the meantime returns 0, a write throws.
 */
public final class FcWires {
    private FcWires() {}

    public static final int DEFAULT_BAUD = 115200;

    /** The wire for an --fc value; IllegalArgumentException for one that isn't understood. */
    public static MavSession.Wire open(String spec) {
        if (spec == null) throw new IllegalArgumentException("--fc missing");
        if (spec.startsWith("serial:")) {
            String rest = spec.substring(7);
            int baud = DEFAULT_BAUD;
            int c = rest.lastIndexOf(':');
            if (c > 0 && rest.substring(c + 1).matches("\\d+")) {
                baud = Integer.parseInt(rest.substring(c + 1));
                rest = rest.substring(0, c);
            }
            if (rest.isEmpty()) throw new IllegalArgumentException("--fc serial: needs a device");
            return new Reopening(new SerialOpener(rest, baud));
        }
        if (spec.startsWith("udp:")) {
            int port = Integer.parseInt(spec.substring(4).trim());
            return new Reopening(new UdpOpener(port));
        }
        if (spec.startsWith("tcp:")) {
            String rest = spec.substring(4);
            int c = rest.lastIndexOf(':');
            if (c <= 0) throw new IllegalArgumentException("--fc tcp:<host>:<port>");
            return new Reopening(new TcpOpener(rest.substring(0, c), Integer.parseInt(rest.substring(c + 1))));
        }
        throw new IllegalArgumentException("--fc must be serial:<device>[:baud], udp:<port> or tcp:<host>:<port>");
    }

    /** An opened connection: as MavSession.Wire. */
    interface Opener {
        MavSession.Wire open() throws IOException;
    }

    /** A wire that opens itself again, at most once a second, after its connection failed. */
    static final class Reopening implements MavSession.Wire {
        private final Opener opener;
        private volatile MavSession.Wire now;
        private volatile boolean closed;
        private long triedAt;

        Reopening(Opener opener) {
            this.opener = opener;
        }

        private MavSession.Wire wire() {
            MavSession.Wire w = now;
            if (w != null || closed) return w;
            synchronized (this) {
                if (now != null || closed) return now;
                long t = FcLink.now();
                if (triedAt != 0 && t - triedAt < 1000) return null;
                triedAt = t;
                try {
                    now = opener.open();
                } catch (IOException | RuntimeException e) {
                    now = null;
                }
                return now;
            }
        }

        private void lost(MavSession.Wire w) {
            synchronized (this) {
                if (now == w) now = null;
            }
            try {
                w.close();
            } catch (RuntimeException ignored) {
                // gone anyway
            }
        }

        @Override
        public void write(byte[] data) throws IOException {
            MavSession.Wire w = wire();
            if (w == null) throw new IOException("no flight controller connection");
            try {
                w.write(data);
            } catch (IOException e) {
                lost(w);
                throw e;
            }
        }

        @Override
        public int read(byte[] buf, int timeoutMs) {
            if (closed) return -1;
            MavSession.Wire w = wire();
            if (w == null) {
                try {
                    Thread.sleep(Math.min(timeoutMs, 200));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return -1;
                }
                return 0;
            }
            try {
                int n = w.read(buf, timeoutMs);
                if (n < 0) {
                    lost(w);
                    return 0;
                }
                return n;
            } catch (IOException e) {
                lost(w);
                return 0;
            }
        }

        @Override
        public void close() {
            closed = true;
            MavSession.Wire w = now;
            now = null;
            if (w != null) w.close();
        }
    }

    static final class SerialOpener implements Opener {
        private final String device;
        private final int baud;

        SerialOpener(String device, int baud) {
            this.device = device;
            this.baud = baud;
        }

        @Override
        public MavSession.Wire open() throws IOException {
            com.fazecast.jSerialComm.SerialPort port = com.fazecast.jSerialComm.SerialPort.getCommPort(device);
            port.setComPortParameters(baud, 8, com.fazecast.jSerialComm.SerialPort.ONE_STOP_BIT, com.fazecast.jSerialComm.SerialPort.NO_PARITY);
            port.setComPortTimeouts(com.fazecast.jSerialComm.SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 200, 1000);
            if (!port.openPort()) throw new IOException(device + " can't be opened");
            return new MavSession.Wire() {
                @Override
                public void write(byte[] data) throws IOException {
                    if (port.writeBytes(data, data.length) != data.length) throw new IOException("write failed");
                }

                @Override
                public int read(byte[] buf, int timeoutMs) {
                    if (!port.isOpen()) return -1;
                    int n = port.readBytes(buf, buf.length);
                    return n < 0 ? -1 : n;
                }

                @Override
                public void close() {
                    port.closePort();
                }
            };
        }
    }

    static final class TcpOpener implements Opener {
        private final String host;
        private final int port;

        TcpOpener(String host, int port) {
            this.host = host;
            this.port = port;
        }

        @Override
        public MavSession.Wire open() throws IOException {
            Socket s = new Socket();
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(host, port), 2000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            return new MavSession.Wire() {
                @Override
                public void write(byte[] data) throws IOException {
                    out.write(data);
                    out.flush();
                }

                @Override
                public int read(byte[] buf, int timeoutMs) throws IOException {
                    s.setSoTimeout(Math.max(1, timeoutMs));
                    try {
                        return in.read(buf);
                    } catch (SocketTimeoutException e) {
                        return 0;
                    }
                }

                @Override
                public void close() {
                    try {
                        s.close();
                    } catch (IOException ignored) {
                        // closed
                    }
                }
            };
        }
    }

    static final class UdpOpener implements Opener {
        private final int port;

        UdpOpener(int port) {
            this.port = port;
        }

        @Override
        public MavSession.Wire open() throws IOException {
            DatagramSocket s = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
            return udpWire(s);
        }
    }

    /** A wire over a bound UDP socket: answers go to the address the last datagram came from. */
    static MavSession.Wire udpWire(DatagramSocket s) {
        return new MavSession.Wire() {
            private volatile InetSocketAddress far;

            @Override
            public void write(byte[] data) throws IOException {
                InetSocketAddress to = far;
                if (to == null) return; // nobody heard yet: dropped, as a serial line with nothing on it
                s.send(new DatagramPacket(data, data.length, to));
            }

            @Override
            public int read(byte[] buf, int timeoutMs) throws IOException {
                if (s.isClosed()) return -1;
                s.setSoTimeout(Math.max(1, timeoutMs));
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (SocketTimeoutException e) {
                    return 0;
                }
                far = new InetSocketAddress(p.getAddress(), p.getPort());
                return p.getLength();
            }

            @Override
            public void close() {
                s.close();
            }
        };
    }
}
