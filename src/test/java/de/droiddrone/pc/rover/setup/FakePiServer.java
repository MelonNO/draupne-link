package de.droiddrone.pc.rover.setup;

import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ExitCallback;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * An SSH server inside the test (Apache MINA SSHD on loopback, a port of its own) that plays a rover's Raspberry Pi with
 * a fresh Raspberry Pi OS: login with the user's password, the facts CHECK reads, sudo asking for the password on its
 * input, uploads by their SHA-256, and install.sh's two phases as the real script behaves (--no-start with the settings,
 * --start refused without the key). Every command and its input are written down; the bad days are switches.
 */
final class FakePiServer implements AutoCloseable {
    enum Sudo { PASSWORD, NOPASS, REFUSED }

    /** One command as it arrived: its step (the first line's name), the command, its input. */
    record Received(String step, String command, byte[] input) {
    }

    final String user = "admin", home = "/home/admin";
    final String password;
    volatile String sudoPassword;
    volatile Sudo sudo = Sudo.PASSWORD;
    volatile String os = "Debian GNU/Linux 12 (bookworm)", arch = "aarch64", model = "Raspberry Pi 5 Model B Rev 1.0";
    volatile long diskKb = 20L * 1024 * 1024, homeKb = 20L * 1024 * 1024;
    volatile String tailscale = "100.64.0.7";
    volatile String java = "";
    volatile boolean ffmpeg, internet = true;
    /** Bytes the next upload may write before the disk is full (-1: room enough). */
    volatile long diskRoomBytes = -1;
    /** The connection is cut after this many bytes of an upload (-1: never). */
    volatile long dropUploadAfter = -1;
    /** --start answers 3 (installed, not running). */
    volatile boolean startStops;
    /** A command that never ends (the step's name), for the time-outs. */
    volatile String hangOn;

    // the Pi's state
    final Map<String, byte[]> uploads = new LinkedHashMap<>();
    final List<String> authorizedKeys = new CopyOnWriteArrayList<>();
    volatile String mode = ""; // "", "system", "user"
    volatile String current = "", previous = "";
    volatile boolean bundledJre;
    final Map<String, String> conf = new LinkedHashMap<>();
    volatile String linkKey = "";
    volatile boolean enabled, running;
    volatile String runningBuild = "";
    /** What happened, in order: "install --no-start", "key", "start", "restart old" ... */
    final List<String> events = new CopyOnWriteArrayList<>();
    /** The conf and the key at the moment of the start (what the rover program read). */
    volatile Map<String, String> confAtStart;
    volatile String keyAtStart;
    final List<Received> received = new CopyOnWriteArrayList<>();
    private final SshServer server;
    private final int port;

    FakePiServer(String password) throws IOException {
        this(password, 0);
    }

    /** @param port 0: any free one; another: that one (a second Pi on the first one's address, the host key changed) */
    FakePiServer(String password, int port) throws IOException {
        this.password = password;
        this.sudoPassword = password;
        server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setPort(port);
        server.setKeyPairProvider(new SimpleGeneratorHostKeyProvider());
        server.setPasswordAuthenticator((u, p, s) -> user.equals(u) && this.password.equals(p));
        server.setCommandFactory((channel, command) -> new Cmd(command));
        server.start();
        this.port = server.getPort();
    }

    int port() {
        return port;
    }

    /** A Pi with an older rover program installed, running with a key, as a system service. */
    void olderRoverProgram(String build, String name) {
        mode = "system";
        current = "releases/" + build;
        conf.put("FC", PiSettings.FC_USB);
        conf.put("CAMERA_URL", "");
        conf.put("NAME", name);
        conf.put("PORT", "");
        linkKey = "older-made-up-key";
        enabled = true;
        running = true;
        runningBuild = build;
        java = "openjdk version \"21.0.5\" 2024-10-15";
        ffmpeg = true;
    }

    List<String> steps() {
        List<String> out = new ArrayList<>();
        for (Received r : received) out.add(r.step().split(" ")[0]);
        return out;
    }

    @Override
    public void close() throws IOException {
        server.stop(true);
    }

    // ------------------------------------------------------------------ a command

    private final class Cmd implements Command {
        private final String command;
        private InputStream in;
        private OutputStream out, err;
        private ExitCallback exit;
        private ChannelSession channel;

        Cmd(String command) {
            this.command = command;
        }

        public void setInputStream(InputStream in) {
            this.in = in;
        }

        public void setOutputStream(OutputStream out) {
            this.out = out;
        }

        public void setErrorStream(OutputStream err) {
            this.err = err;
        }

        public void setExitCallback(ExitCallback callback) {
            this.exit = callback;
        }

        public void start(ChannelSession channel, Environment env) {
            this.channel = channel;
            Thread t = new Thread(this::serve, "fakePi");
            t.setDaemon(true);
            t.start();
        }

        public void destroy(ChannelSession channel) {
        }

        private void serve() {
            String step = PiScripts.step(command);
            StringBuilder o = new StringBuilder(), e = new StringBuilder();
            int code;
            try {
                if (step.equals(hangOn)) {
                    received.add(new Received(step, command, new byte[0]));
                    Thread.sleep(600_000);
                    return;
                }
                code = handle(step, o, e);
            } catch (Dropped d) {
                channel.getSession().close(true);
                return;
            } catch (Exception x) {
                e.append("fake Pi: ").append(x).append('\n');
                code = 99;
            }
            try {
                out.write(o.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
                err.write(e.toString().getBytes(StandardCharsets.UTF_8));
                err.flush();
            } catch (IOException ignored) {
                // gone
            }
            exit.onExit(code);
        }

        /** The command's whole input (a drop or a full disk on the way when switched on). */
        private byte[] input(boolean upload, StringBuilder e) throws IOException, Dropped {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                b.write(buf, 0, n);
                if (upload && dropUploadAfter >= 0 && b.size() > dropUploadAfter) throw new Dropped();
            }
            return b.toByteArray();
        }

        private int handle(String step, StringBuilder o, StringBuilder e) throws Exception {
            String name = step.split(" ")[0];
            byte[] input = input(name.equals("upload"), e);
            received.add(new Received(step, command, input));
            String first = new String(input, StandardCharsets.UTF_8).split("\n", 2)[0];
            switch (name) {
                case "facts" -> {
                    facts(o);
                    return 0;
                }
                case "sudo" -> {
                    return sudoAsks(first, e) ? 0 : 1;
                }
                case "pckey" -> {
                    if (first.isBlank()) return 7;
                    if (authorizedKeys.contains(first)) o.append("KEYTHERE\n");
                    else {
                        authorizedKeys.add(first);
                        o.append("KEYADDED\n");
                    }
                    return 0;
                }
                case "have" -> {
                    byte[] f = uploads.get(step.substring(5));
                    if (f != null) o.append(sha(f)).append('\n');
                    return 0;
                }
                case "upload" -> {
                    String file = step.substring(7);
                    if (diskRoomBytes >= 0 && input.length > diskRoomBytes) {
                        e.append("cat: write error: No space left on device\n");
                        return 1;
                    }
                    String want = between(command, "if [ \"$s\" = '", "' ]");
                    if (!sha(input).equals(want)) {
                        o.append("DAMAGED ").append(sha(input)).append('\n');
                        return 6;
                    }
                    uploads.put(file, input);
                    o.append("UPLOADED\n");
                    return 0;
                }
                case "script" -> {
                    boolean any = uploads.keySet().stream().anyMatch(k -> k.startsWith("draupne-rover-") && !k.startsWith("draupne-rover-jre-"));
                    if (!any) {
                        e.append("tar: no such file\n");
                        return 2;
                    }
                    uploads.put("install.sh", new byte[]{1});
                    o.append("SCRIPT\n");
                    return 0;
                }
                case "install" -> {
                    return installSh(true, first, o, e);
                }
                case "linkkey" -> {
                    if (mode.isEmpty()) {
                        o.append("NOSTATE\n");
                        return 5;
                    }
                    boolean wantUser = command.contains("\"$HOME/" + PiScripts.STATE_USER + "\"");
                    if (wantUser != mode.equals("user")) {
                        o.append("NOSTATE\n");
                        return 5;
                    }
                    if (!first.startsWith("key=")) return 1;
                    linkKey = first.substring(4);
                    events.add("key");
                    o.append("KEYSET\n");
                    return 0;
                }
                case "start" -> {
                    return installSh(false, first, o, e);
                }
                case "tidy" -> {
                    uploads.clear();
                    return 0;
                }
                default -> {
                    e.append("unknown command\n");
                    return 127;
                }
            }
        }

        /** sudo -S -k -p '': the input's first line is the password. */
        private boolean sudoAsks(String line, StringBuilder e) {
            if (sudo == Sudo.REFUSED) {
                e.append(user).append(" is not in the sudoers file.\n");
                return false;
            }
            if (sudo == Sudo.NOPASS) return true;
            if (!sudoPassword.equals(line)) {
                e.append("Sorry, try again.\nsudo: 1 incorrect password attempt\n");
                return false;
            }
            return true;
        }

        /** install.sh as the real one behaves, run as the command says (sudo -S, sudo -n, or the user mode). */
        private int installSh(boolean install, String firstLine, StringBuilder o, StringBuilder e) {
            String line = command.substring(command.indexOf('\n') + 1);
            List<String> w = Shell.words(line);
            List<String> inner;
            boolean root;
            if (!w.isEmpty() && w.get(0).equals("sudo")) {
                root = true;
                boolean s = w.contains("-S");
                if (s) {
                    if (!(w.contains("-k") && w.contains("-p"))) throw new IllegalStateException("sudo -S without -k -p ''");
                    if (!sudoAsks(firstLine, e)) return 1;
                } else if (sudo != Sudo.NOPASS) {
                    e.append("sudo: a password is required\n");
                    return 1;
                }
                inner = Shell.words(w.get(w.size() - 1));
            } else {
                root = false;
                inner = w;
            }
            if (!inner.get(0).equals("exec") || !inner.get(1).equals("</dev/null;")) throw new IllegalStateException("input not closed: " + inner);
            int at = inner.indexOf("bash");
            if (!inner.get(at + 1).equals(home + "/" + PiScripts.UPLOAD + "/install.sh")) throw new IllegalStateException("not the uploaded install.sh");
            List<String> args = inner.subList(at + 2, inner.size());
            boolean userMode = args.contains("--user-mode");
            if (userMode == root) throw new IllegalStateException("user mode as root, or the system mode without root");
            if (!install) { // --start
                if (!args.equals(userMode ? List.of("--user-mode", "--start") : List.of("--start"))) throw new IllegalStateException("start args " + args);
                if (current.isEmpty()) {
                    e.append("ERROR: nothing installed: install first\n");
                    return 1;
                }
                if (linkKey.isEmpty()) {
                    e.append("ERROR: no link key in rover.properties: not started\n");
                    return 1;
                }
                enabled = true;
                running = !startStops;
                runningBuild = current.substring("releases/".length());
                confAtStart = new LinkedHashMap<>(conf);
                keyAtStart = linkKey;
                events.add("start");
                if (startStops) {
                    o.append("NOT RUNNING: draupne-rover is activating - see the log above.\n");
                    return 3;
                }
                o.append("OK: draupne-rover is running (").append(runningBuild).append(").\n");
                return 0;
            }
            Map<String, String> a = new LinkedHashMap<>();
            for (int i = 0; i < args.size(); i++) {
                String k = args.get(i);
                if (List.of("--user", "--bundle", "--jre", "--name", "--port", "--camera", "--fc").contains(k)) a.put(k, args.get(++i));
                else a.put(k, "");
            }
            if (!a.containsKey("--no-start")) throw new IllegalStateException("an install without --no-start would start it");
            if (!userMode && !user.equals(a.get("--user"))) throw new IllegalStateException("--user " + a.get("--user"));
            String bundle = a.get("--bundle").substring(a.get("--bundle").lastIndexOf('/') + 1);
            if (!uploads.containsKey(bundle)) {
                e.append("ERROR: no program archive\n");
                return 1;
            }
            boolean java21 = java.contains("\"21") || bundledJre;
            if (a.containsKey("--jre")) {
                if (!uploads.containsKey(a.get("--jre").substring(a.get("--jre").lastIndexOf('/') + 1))) {
                    e.append("ERROR: no such Java runtime archive\n");
                    return 1;
                }
                bundledJre = true;
                java21 = true;
            }
            if (!java21) {
                if (userMode) {
                    e.append("ERROR: user mode installs no packages - the Pi's owner must run:  sudo apt-get install -y openjdk-21-jre-headless\n");
                    return 1;
                }
                if (!internet) {
                    e.append("ERROR: no Java 21: apt could not install openjdk-21-jre-headless (offline?)\n");
                    return 1;
                }
                java = "openjdk version \"21.0.5\" 2024-10-15";
            }
            if (!ffmpeg) {
                if (userMode) {
                    e.append("ERROR: user mode installs no packages - the Pi's owner must run:  sudo apt-get install -y ffmpeg\n");
                    return 1;
                }
                if (internet) ffmpeg = true;
                else e.append("WARNING: ffmpeg could not be installed (offline?): no camera until 'sudo apt-get install ffmpeg'\n");
            }
            mode = userMode ? "user" : "system";
            String build = bundle.replace("draupne-rover-", "").replace(".tar.gz", "") + "-made-up";
            if (!current.equals("releases/" + build)) {
                previous = current;
                current = "releases/" + build;
            }
            if (conf.isEmpty()) {
                conf.put("FC", PiSettings.FC_USB);
                conf.put("CAMERA_URL", "");
                conf.put("NAME", "");
                conf.put("PORT", "");
                conf.put("WAIT_TAILSCALE", "60");
            }
            conf.put("NAME", a.get("--name"));
            conf.put("PORT", a.get("--port"));
            conf.put("CAMERA_URL", a.get("--camera"));
            conf.put("FC", a.get("--fc"));
            events.add("install --no-start");
            o.append("Installed, NOT started (--no-start): the link key next, then install.sh --start.\n");
            return 0;
        }

        private void facts(StringBuilder o) {
            Map<String, String> f = new LinkedHashMap<>();
            f.put("HOME", home);
            f.put("ME", user);
            f.put("OS", os);
            f.put("ARCH", arch);
            f.put("MODEL", model);
            f.put("DISK", Long.toString(diskKb));
            f.put("HOMEDISK", Long.toString(homeKb));
            f.put("CLOCK", Long.toString(System.currentTimeMillis() / 1000));
            f.put("TS", tailscale);
            f.put("JAVA", java);
            f.put("JRES", bundledJre && mode.equals("system") ? "21.0.0+0" : "");
            f.put("JREU", bundledJre && mode.equals("user") ? "21.0.0+0" : "");
            f.put("FFMPEG", ffmpeg ? "/usr/bin/ffmpeg" : "");
            f.put("SUDO", sudo == Sudo.NOPASS ? "nopass" : "ask");
            f.put("ROVERS", mode.equals("system") ? current : "");
            f.put("ROVERU", mode.equals("user") ? current : "");
            f.put("NAMES", mode.equals("system") ? conf.getOrDefault("NAME", "") : "");
            f.put("NAMEU", mode.equals("user") ? conf.getOrDefault("NAME", "") : "");
            f.put("NET", internet ? "yes" : "no");
            f.put("END", "1");
            f.forEach((k, v) -> o.append(k).append('=').append(v).append('\n'));
        }
    }

    private static final class Dropped extends Exception {
    }

    static String sha(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String between(String s, String a, String b) {
        int i = s.indexOf(a);
        if (i < 0) return "";
        int j = s.indexOf(b, i + a.length());
        return j < 0 ? "" : s.substring(i + a.length(), j);
    }

    /** The shell's words of a line: single quotes (with '\'' inside), double quotes, backslashes. */
    static final class Shell {
        static List<String> words(String line) {
            List<String> out = new ArrayList<>();
            StringBuilder w = new StringBuilder();
            boolean in = false;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == '\'') {
                    int j = line.indexOf('\'', i + 1);
                    w.append(line, i + 1, j);
                    i = j;
                    in = true;
                } else if (c == '"') {
                    int j = line.indexOf('"', i + 1);
                    w.append(line, i + 1, j);
                    i = j;
                    in = true;
                } else if (c == '\\' && i + 1 < line.length()) {
                    w.append(line.charAt(++i));
                    in = true;
                } else if (Character.isWhitespace(c)) {
                    if (in) out.add(w.toString());
                    w.setLength(0);
                    in = false;
                } else {
                    w.append(c);
                    in = true;
                }
            }
            if (in) out.add(w.toString());
            return out;
        }
    }
}
