package de.droiddrone.rover.pi;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * PLACEHOLDER - replaced by agent A's class at merge. Only here so the Pi's install path (tools/rover, gradle
 * roverBundle) can be tried before the real rover program exists.
 *
 * <p>Prints its arguments, checks what the real program will need on the Pi (the state folder writable, the serial
 * port readable, jSerialComm's native library loading), then a heartbeat line every 10 s until stopped. Opens no port,
 * sends nothing. Plain Java, no AWT.
 */
public final class RoverPi {
    private RoverPi() {}

    public static void main(String[] args) throws InterruptedException {
        say("RoverPi PLACEHOLDER started (not the real rover program). Args: " + String.join(" ", args));
        say("Java " + System.getProperty("java.version") + " (" + System.getProperty("java.vendor") + ") on "
                + System.getProperty("os.name") + " " + System.getProperty("os.arch")
                + ", headless=" + System.getProperty("java.awt.headless"));
        String state = value(args, "--state");
        if (state != null) {
            Path dir = Path.of(state);
            say("State folder " + dir + ": " + (Files.isDirectory(dir) && Files.isWritable(dir) ? "writable" : "NOT writable"));
        }
        String fc = value(args, "--fc");
        if (fc != null && fc.startsWith("serial:")) {
            String dev = fc.substring("serial:".length());
            int comma = dev.indexOf(',');
            if (comma >= 0) dev = dev.substring(0, comma);
            Path p = Path.of(dev);
            say("Flight controller port " + p + ": " + (!Files.exists(p) ? "not there (Pixhawk unplugged?)"
                    : Files.isReadable(p) && Files.isWritable(p) ? "readable and writable" : "NO ACCESS (dialout group?)"));
        }
        listSerialPorts();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> say("RoverPi placeholder stopping"), "stop"));
        long n = 0;
        while (true) {
            Thread.sleep(10_000);
            say("RoverPi placeholder heartbeat " + (++n));
        }
    }

    /** jSerialComm's native part for this machine (linux-aarch64 on the Pi) loaded: the real program needs it. */
    private static void listSerialPorts() {
        try {
            com.fazecast.jSerialComm.SerialPort[] ports = com.fazecast.jSerialComm.SerialPort.getCommPorts();
            StringBuilder sb = new StringBuilder("jSerialComm " + com.fazecast.jSerialComm.SerialPort.getVersion()
                    + " loaded, serial ports: " + ports.length);
            for (com.fazecast.jSerialComm.SerialPort p : ports) {
                sb.append("\n  ").append(p.getSystemPortPath()).append(" - ").append(p.getDescriptivePortName());
            }
            say(sb.toString());
        } catch (Throwable t) {
            say("jSerialComm could NOT load: " + t);
        }
    }

    private static String value(String[] args, String name) {
        for (int i = 0; i + 1 < args.length; i++) {
            if (name.equals(args[i])) return args[i + 1];
        }
        return null;
    }

    private static void say(String line) {
        System.out.println(Instant.now() + " " + line);
        System.out.flush();
    }
}
