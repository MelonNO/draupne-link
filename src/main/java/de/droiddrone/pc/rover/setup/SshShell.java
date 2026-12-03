package de.droiddrone.pc.rover.setup;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchChangedHostKeyException;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.UserInfo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Set;

/**
 * Rover round 8: one SSH connection to a rover's Pi with the pilot's password (JSch: Windows' own ssh.exe takes a
 * password only from a terminal). The password goes to JSch's login as bytes, which JSch zeroes once it has logged in;
 * JSch's log stays off (its default; nothing here sets one). The Pi's host key: a new one is taken and written to this
 * PC's known_hosts (as ssh -o StrictHostKeyChecking=accept-new does, so the scripts and ssh.exe agree later), a changed
 * one refused. Keep-alives every 15 s, four missed ones end it: a dead network breaks a command within about a minute.
 */
public final class SshShell implements PiShell {
    static final int CONNECT_MS = 15_000, ALIVE_MS = 15_000, ALIVE_COUNT = 4;
    private final Session session;

    private SshShell(Session session) {
        this.session = session;
    }

    /**
     * Logs in. The login's password is read here, not wiped (the caller wipes the login when its step is done).
     * @param knownHosts this PC's known_hosts (~/.ssh/known_hosts; tests: a file of their own)
     */
    public static SshShell open(PiLogin login, Path knownHosts) throws PiFailure {
        return open(login, knownHosts, CONNECT_MS);
    }

    /** As {@link #open(PiLogin, Path)}, giving up on a Pi that does not log in within connectMs. */
    static SshShell open(PiLogin login, Path knownHosts, int connectMs) throws PiFailure {
        JSch jsch = new JSch();
        Session s;
        byte[] pw = null;
        try {
            if (Files.isRegularFile(knownHosts)) jsch.setKnownHosts(knownHosts.toString());
            jsch.setHostKeyRepository(new AcceptNew(jsch.getHostKeyRepository(), knownHosts));
            s = jsch.getSession(login.user, login.host, login.port);
            pw = login.passwordBytes();
            s.setPassword(pw); // JSch copies it and zeroes its copy at the end of connect
            s.setConfig("StrictHostKeyChecking", "yes"); // with AcceptNew: a new key taken, a changed one refused
            s.setConfig("PreferredAuthentications", "password,keyboard-interactive");
            s.setServerAliveInterval(ALIVE_MS);
            s.setServerAliveCountMax(ALIVE_COUNT);
            s.connect(connectMs);
        } catch (JSchException e) {
            throw new PiFailure(why(e, login));
        } finally {
            PiLogin.wipe(pw);
        }
        return new SshShell(s);
    }

    /** The plain line for a login that failed. */
    static String why(JSchException e, PiLogin login) {
        String h = login.host;
        String m = String.valueOf(e.getMessage());
        Throwable c = e.getCause();
        if (e instanceof JSchChangedHostKeyException) {
            return h + "'s SSH key is not the one this PC knew (a new SD card?). If so, run  ssh-keygen -R " + h
                    + "  in PowerShell, then CHECK again.";
        }
        if (m.startsWith("Auth")) return "Wrong user or password for " + h + ": check both, then CHECK again.";
        if (c instanceof java.net.UnknownHostException || m.contains("UnknownHostException")) {
            return "No device called " + h + ": pick the Pi from the list, or type its Tailscale name or address.";
        }
        if (c instanceof java.net.ConnectException || m.contains("Connection refused")) {
            return h + " refuses SSH: turn SSH on for the Pi (Raspberry Pi Imager, or sudo raspi-config), then CHECK again.";
        }
        if (c instanceof java.net.SocketTimeoutException || m.toLowerCase(java.util.Locale.ROOT).contains("timeout")
                || m.toLowerCase(java.util.Locale.ROOT).contains("timed out")) {
            return h + " does not answer: is the Pi on, and online in Tailscale? Then CHECK again.";
        }
        return "Could not log in to " + h + ": " + m;
    }

    @Override
    public Answer run(String command, InputStream input, long timeoutMs) throws IOException {
        ChannelExec ch;
        OutputStream toPi;
        InputStream out, err;
        try {
            ch = (ChannelExec) session.openChannel("exec");
            ch.setCommand(command);
            toPi = ch.getOutputStream();
            out = ch.getInputStream();
            err = ch.getExtInputStream();
            ch.connect((int) Math.max(1000, Math.min(timeoutMs, CONNECT_MS)));
        } catch (JSchException e) {
            throw new Broken("the connection to the Pi broke", e);
        }
        Thread feeder = new Thread(() -> {
            try (OutputStream o = toPi) { // closing it ends the command's input
                if (input != null) input.transferTo(o);
            } catch (IOException ignored) {
                // the command ended, or the connection broke: seen below
            } finally {
                try {
                    if (input != null) input.close();
                } catch (IOException ignored) {
                    // nothing kept
                }
            }
        }, "piShellInput");
        feeder.setDaemon(true);
        feeder.start();
        ByteArrayOutputStream o = new ByteArrayOutputStream(), e = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long end = System.nanoTime() + timeoutMs * 1_000_000L;
        try {
            while (true) {
                boolean closed = ch.isClosed();
                drain(out, o, buf);
                drain(err, e, buf);
                if (closed) break;
                if (!session.isConnected()) throw new Broken("the connection to the Pi broke", null);
                if (System.nanoTime() > end) throw new TimedOut("no end after " + timeoutMs / 1000 + " s");
                Thread.sleep(20);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new Broken("stopped", ie);
        } finally {
            ch.disconnect();
            feeder.interrupt();
        }
        int exit = ch.getExitStatus();
        if (exit < 0) throw new Broken("the connection to the Pi broke", null); // closed without an exit status
        return new Answer(exit, o.toString(StandardCharsets.UTF_8), e.toString(StandardCharsets.UTF_8));
    }

    private static void drain(InputStream in, ByteArrayOutputStream to, byte[] buf) throws IOException {
        int n;
        while (in.available() > 0 && (n = in.read(buf, 0, Math.min(buf.length, in.available()))) > 0) to.write(buf, 0, n);
    }

    @Override
    public void close() {
        session.disconnect();
    }

    /**
     * ssh's accept-new: a host key not known yet is taken (a line appended to this PC's known_hosts - never the whole
     * file rewritten, as JSch's own repository would), a changed one is CHANGED (refused by StrictHostKeyChecking=yes).
     */
    static final class AcceptNew implements HostKeyRepository {
        private final HostKeyRepository known;
        private final Path file;
        private final Set<String> taken = new HashSet<>();

        AcceptNew(HostKeyRepository known, Path file) {
            this.known = known;
            this.file = file;
        }

        @Override
        public int check(String host, byte[] key) {
            int r = known.check(host, key);
            if (r != NOT_INCLUDED) return r;
            try {
                HostKey k = new HostKey(host, key);
                String line = k.getHost() + " " + k.getType() + " " + k.getKey();
                if (taken.add(line)) {
                    Files.createDirectories(file.getParent());
                    String before = Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
                    String sep = before.isEmpty() || before.endsWith("\n") ? "" : "\n";
                    Files.writeString(file, sep + line + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                }
                return OK;
            } catch (JSchException | IOException e) {
                return NOT_INCLUDED; // refused by StrictHostKeyChecking=yes
            }
        }

        @Override
        public void add(HostKey hostkey, UserInfo ui) {
            // keys are taken in check()
        }

        @Override
        public void remove(String host, String type) {
            // never: a changed key is the pilot's to remove (ssh-keygen -R)
        }

        @Override
        public void remove(String host, String type, byte[] key) {
        }

        @Override
        public String getKnownHostsRepositoryID() {
            return file.toString();
        }

        @Override
        public HostKey[] getHostKey() {
            return known.getHostKey();
        }

        @Override
        public HostKey[] getHostKey(String host, String type) {
            return known.getHostKey(host, type);
        }
    }
}
