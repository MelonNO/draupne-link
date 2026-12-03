package de.droiddrone.pc.rover.setup;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Round 8: the app and install.sh cannot drift - the arguments the app's own commands give install.sh (PiScripts:
 * --no-start with the settings, then --start) and the app's link key command run against the REAL tools/rover/pi
 * install.sh under a test root (its --root switch: files there, system commands only printed), with bash (Git Bash on
 * Windows; skipped where there is none). The test root needs --user for the user mode (the real Pi takes `id -un`).
 */
class PiScriptsMatchInstallShTest {
    @TempDir
    Path dir;
    Path repo, bash;

    @BeforeEach
    void setUp() {
        Path r = Path.of("").toAbsolutePath();
        while (r != null && !Files.exists(r.resolve("settings.gradle"))) r = r.getParent();
        repo = r;
        Path git = Path.of(System.getenv().getOrDefault("ProgramFiles", "C:\\Program Files"), "Git", "bin", "bash.exe");
        bash = Files.isRegularFile(git) ? git : Files.isRegularFile(Path.of("/bin/bash")) ? Path.of("/bin/bash") : null;
        assumeTrue(bash != null && repo != null, "bash and the repo");
    }

    /** A path as bash takes it (C:\x -> /c/x on Windows: tar reads "C:" as a host). */
    String p(Path f) {
        String s = f.toAbsolutePath().toString().replace('\\', '/');
        return s.length() > 1 && s.charAt(1) == ':' ? "/" + Character.toLowerCase(s.charAt(0)) + s.substring(2) : s;
    }

    record Ran(int exit, String out) {
    }

    Ran run(Map<String, String> env, String input, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(bash.toString());
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().put("MSYS", "winsymlinks:sys");
        pb.environment().put("TMPDIR", p(dir.resolve("tmp")));
        Files.createDirectories(dir.resolve("tmp"));
        pb.environment().putAll(env);
        Process pr = pb.start();
        if (input != null) pr.getOutputStream().write(input.getBytes(StandardCharsets.UTF_8));
        pr.getOutputStream().close();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try {
                pr.getInputStream().transferTo(out);
            } catch (Exception ignored) {
            }
        });
        reader.start();
        if (!pr.waitFor(120, TimeUnit.SECONDS)) {
            pr.destroyForcibly();
            fail("bash did not end: " + cmd);
        }
        reader.join(5000);
        return new Ran(pr.exitValue(), out.toString(StandardCharsets.UTF_8));
    }

    /** A small program archive with the real scripts and templates (as roverStage lays them out). */
    Path bundle() throws Exception {
        String top = "draupne-rover-9.9.9";
        String script = String.join("\n", "set -e", "d=" + p(dir.resolve("stage")) + "/" + top, "pi=" + p(repo.resolve("tools/rover/pi")),
                "mkdir -p $d/bin $d/lib", "cp $pi/rover-pi $d/bin/rover-pi", "cp $pi/install.sh $pi/uninstall.sh $pi/*.service $pi/draupne-rover.conf $pi/*.rules $d/",
                "sed -i 's/\\r$//' $d/bin/rover-pi $d/*.sh $d/*.service $d/*.conf $d/*.rules", "chmod +x $d/bin/rover-pi $d/*.sh",
                "printf 'made up\\n' > $d/lib/draupne-link-rover.jar", "printf 'VERSION=9.9.9\\nBUILD=9.9.9-made-up\\n' > $d/VERSION",
                "tar -czf " + p(dir) + "/" + top + ".tar.gz -C " + p(dir.resolve("stage")) + " " + top);
        Ran r = run(Map.of(), null, "-c", script);
        assertEquals(0, r.exit(), r.out());
        return dir.resolve(top + ".tar.gz");
    }

    /** install.sh's arguments in an app command (after the uploaded install.sh's path), the bundle's path made local. */
    static List<String> installArgs(String command, String localBundle) {
        List<String> w = FakePiServer.Shell.words(command.substring(command.indexOf('\n') + 1));
        if (w.get(0).equals("sudo")) w = FakePiServer.Shell.words(w.get(w.size() - 1));
        int at = w.indexOf("bash");
        assertTrue(w.get(at + 1).endsWith("/" + PiScripts.UPLOAD + "/install.sh"), "the uploaded install.sh: " + w);
        List<String> a = new ArrayList<>(w.subList(at + 2, w.size()));
        int b = a.indexOf("--bundle");
        if (b >= 0) a.set(b + 1, localBundle);
        return a;
    }

    @Test
    void theSystemInstallsArgumentsAreTheScripts() throws Exception {
        Path b = bundle();
        Path root = dir.resolve("root");
        List<String> args = installArgs(PiScripts.install(PiScripts.Root.SUDO_PASSWORD, "/home/admin", "admin", b.getFileName().toString(), null,
                PiSettings.of("RoverBravo", "")), p(b));
        List<String> cmd = new ArrayList<>(List.of(p(repo.resolve("tools/rover/pi/install.sh")), "--root", p(root)));
        cmd.addAll(args);
        Ran r = run(Map.of("TEST_IN_DIALOUT", "1"), null, cmd.toArray(String[]::new));
        assertEquals(0, r.exit(), r.out());
        String conf = Files.readString(root.resolve("etc/draupne-rover.conf"));
        assertTrue(conf.contains("\nNAME=RoverBravo\n"), conf);
        assertTrue(conf.contains("\nPORT=\n"), conf);
        assertTrue(conf.contains("\nCAMERA_URL=" + PiSettings.CAMERA + "\n"), conf);
        assertTrue(conf.contains("FC=" + PiSettings.FC_USB + "\n"), conf);
        assertTrue(r.out().contains("NOT started"), r.out());
        assertFalse(r.out().contains("would: systemctl restart") || r.out().contains("would: systemctl enable"), "nothing started: " + r.out());
        // the app's start: refused by the script without the key
        List<String> start = new ArrayList<>(List.of(p(repo.resolve("tools/rover/pi/install.sh")), "--root", p(root)));
        start.addAll(installArgs(PiScripts.start(PiScripts.Root.SUDO_PASSWORD, "/home/admin"), p(b)));
        Ran s = run(Map.of(), null, start.toArray(String[]::new));
        assertNotEquals(0, s.exit(), s.out());
        assertTrue(s.out().contains("no link key"), s.out());
    }

    @Test
    void theUserModeWithTheAppsKeyCommandStartsOnlyWithTheKey() throws Exception {
        Path b = bundle();
        Path root = dir.resolve("root-user");
        Path home = root.resolve("home/pilot");
        String script = p(repo.resolve("tools/rover/pi/install.sh"));
        List<String> cmd = new ArrayList<>(List.of(script, "--root", p(root), "--user", "pilot"));
        cmd.addAll(installArgs(PiScripts.install(PiScripts.Root.USER_MODE, "/home/pilot", "pilot", b.getFileName().toString(), null,
                PiSettings.of("RoverEcho", "7101")), p(b)));
        Ran r = run(Map.of("TEST_IN_DIALOUT", "1", "TEST_LINGER", "0"), null, cmd.toArray(String[]::new));
        assertEquals(0, r.exit(), r.out());
        assertTrue(r.out().contains("would: loginctl enable-linger pilot"), r.out());
        assertFalse(r.out().contains("would: systemctl --user restart") || r.out().contains("would: systemctl --user enable"), r.out());
        assertTrue(Files.readString(home.resolve(".config/draupne-rover.conf")).contains("\nPORT=7101\n"));
        // the app's own key command, as the login user (HOME), the key on its input only
        Ran k = run(Map.of("HOME", p(home)), "key=made-up-link-key-0042\n", "-c", PiScripts.linkKey(true));
        assertEquals(0, k.exit(), k.out());
        assertTrue(k.out().contains("KEYSET"), k.out());
        String props = Files.readString(home.resolve("draupne-rover/state/rover.properties"));
        assertTrue(props.contains("\nkey=made-up-link-key-0042"), props);
        assertTrue(props.contains("# DRAUPNE Link rover program"), "the file's own lines kept: " + props);
        // then the app's start
        List<String> start = new ArrayList<>(List.of(script, "--root", p(root), "--user", "pilot"));
        start.addAll(installArgs(PiScripts.start(PiScripts.Root.USER_MODE, "/home/pilot"), p(b)));
        Ran s = run(Map.of(), null, start.toArray(String[]::new));
        assertEquals(0, s.exit(), s.out());
        assertTrue(s.out().contains("would: systemctl --user enable draupne-rover") && s.out().contains("would: systemctl --user restart draupne-rover"), s.out());
        assertFalse(s.out().contains("made-up-link-key-0042"), "the key never printed");
        // the key command again: one key line
        Ran k2 = run(Map.of("HOME", p(home)), "key=made-up-link-key-0043\n", "-c", PiScripts.linkKey(true));
        assertEquals(0, k2.exit(), k2.out());
        String props2 = Files.readString(home.resolve("draupne-rover/state/rover.properties"));
        assertEquals(1, props2.lines().filter(l -> l.startsWith("key=")).count(), props2);
        assertTrue(props2.contains("key=made-up-link-key-0043"), props2);
    }
}
