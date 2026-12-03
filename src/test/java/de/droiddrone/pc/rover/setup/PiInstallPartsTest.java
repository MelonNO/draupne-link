package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.setup.Tailscale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Round 8, the Pi install's parts on the PC side: where the rover program to send is found (and the plain line when it
 * is not), this PC's SSH key (read, or made once with ssh-keygen - never over a private key), the PI list from this
 * PC's Tailscale (Linux devices, online first), the login's own rules (its text never holds the password).
 */
class PiInstallPartsTest {
    @TempDir
    Path dir;

    @Test
    void theBundleIsFoundByItsPropertiesOrAsTheNewestArchive() throws Exception {
        Path a = Files.createDirectories(dir.resolve("a"));
        Files.writeString(a.resolve("draupne-rover-1.0.74.tar.gz"), "x");
        Files.writeString(a.resolve("draupne-rover-jre-21.0.13.1_2.tar.gz"), "j");
        Files.writeString(a.resolve("bundle.properties"), "build=1.0.74-20261203-120000\nprogram=draupne-rover-1.0.74.tar.gz\njre=draupne-rover-jre-21.0.13.1_2.tar.gz\n");
        RoverBundle b = RoverBundle.find(List.of(dir.resolve("none"), a));
        assertEquals(a.resolve("draupne-rover-1.0.74.tar.gz"), b.program());
        assertEquals("1.0.74-20261203-120000", b.build());
        assertEquals("draupne-rover-1.0.74", b.top());
        assertEquals(a.resolve("draupne-rover-jre-21.0.13.1_2.tar.gz"), b.jre());

        Path n = Files.createDirectories(dir.resolve("n")); // no properties: the newest program, never the runtime
        Files.writeString(n.resolve("draupne-rover-1.0.73.tar.gz"), "old");
        Files.writeString(n.resolve("draupne-rover-1.0.74.tar.gz"), "new");
        Files.writeString(n.resolve("draupne-rover-jre-21.0.13.1_2.tar.gz"), "j");
        Files.setLastModifiedTime(n.resolve("draupne-rover-1.0.73.tar.gz"), FileTime.fromMillis(1_000_000));
        Files.setLastModifiedTime(n.resolve("draupne-rover-jre-21.0.13.1_2.tar.gz"), FileTime.fromMillis(System.currentTimeMillis() + 60_000));
        RoverBundle nb = RoverBundle.find(List.of(n));
        assertEquals(n.resolve("draupne-rover-1.0.74.tar.gz"), nb.program());
        assertEquals(n.resolve("draupne-rover-jre-21.0.13.1_2.tar.gz"), nb.jre());

        Path e = Files.createDirectories(dir.resolve("e"));
        Files.writeString(e.resolve("bundle.properties"), "program=../../elsewhere.tar.gz\n");
        assertNull(RoverBundle.find(List.of(e, dir.resolve("missing"))), "nothing to send: none");
        assertTrue(RoverBundle.MISSING.contains("gradlew roverBundle"), "the missing line says how to make it");
    }

    @Test
    void aSourceBuildLooksInItsBuildRover() {
        Path repo = Path.of("").toAbsolutePath();
        while (repo != null && !Files.exists(repo.resolve("build.gradle"))) repo = repo.getParent();
        assertNotNull(repo);
        assertTrue(RoverBundle.places().contains(repo.resolve("build").resolve("rover")), RoverBundle.places().toString());
    }

    @Test
    void thisPcsKeyIsReadOrMadeOnceAndNeverOverAPrivateKey() throws Exception {
        Path ssh = dir.resolve(".ssh");
        int[] made = {0};
        PcSshKey key = new PcSshKey(ssh, priv -> {
            made[0]++;
            Files.writeString(priv, "made-up private");
            Files.writeString(Path.of(priv + ".pub"), "ssh-ed25519 AAAAmadeupnew draupne-link\n");
            return true;
        });
        assertEquals("ssh-ed25519 AAAAmadeupnew draupne-link", key.get(), "made when there is none");
        assertEquals("ssh-ed25519 AAAAmadeupnew draupne-link", key.get(), "then read");
        assertEquals(1, made[0], "made once");

        Path other = dir.resolve("other");
        Files.createDirectories(other);
        Files.writeString(other.resolve("id_ed25519"), "a private key whose .pub is gone");
        PcSshKey keep = new PcSshKey(other, priv -> fail("never over a private key"));
        assertNull(keep.get());
        assertEquals("a private key whose .pub is gone", Files.readString(other.resolve("id_ed25519")));
    }

    @Test
    void windowsOwnSshKeygenMakesAKeyWithNoPassphrase() throws Exception {
        Path exe = Path.of(System.getenv().getOrDefault("SystemRoot", "C:\\Windows"), "System32", "OpenSSH", "ssh-keygen.exe");
        assumeTrue(Files.isRegularFile(exe), "Windows' OpenSSH");
        Path ssh = dir.resolve("keygen").resolve(".ssh");
        String k = new PcSshKey(ssh, PcSshKey::sshKeygen).get(); // into the test's folder only
        assertNotNull(k, "a key made");
        assertTrue(k.startsWith("ssh-ed25519 ") && k.endsWith(" draupne-link"), k);
        assertTrue(Files.readString(ssh.resolve("id_ed25519")).contains("OPENSSH PRIVATE KEY"));
    }

    @Test
    void thePiListIsThisTailnetsLinuxDevicesOnlineFirst() {
        Tailscale.Status s = new Tailscale.Status(true, true, "Running", "", "100.64.0.1", "this-pc", List.of(
                new Tailscale.Peer("zeta-pi", "linux", true, "100.64.0.12", "", ""),
                new Tailscale.Peer("old-pi", "linux", false, "100.64.0.11", "", ""),
                new Tailscale.Peer("alpha-pi", "linux", true, "100.64.0.10", "", ""),
                new Tailscale.Peer("a-drone", "android", true, "100.64.0.20", "", ""),
                new Tailscale.Peer("a-pc", "windows", true, "100.64.0.21", "", "")));
        List<RoverSetupSteps.PiDevice> d = SshPi.linuxDevices(s);
        assertEquals(List.of("alpha-pi", "zeta-pi", "old-pi"), d.stream().map(RoverSetupSteps.PiDevice::name).toList());
        assertEquals("alpha-pi  100.64.0.10", d.get(0).toString());
        assertEquals("old-pi  100.64.0.11  (offline)", d.get(2).toString());
        assertTrue(SshPi.linuxDevices(new Tailscale.Status(true, false, "Stopped", "", "", "", List.of())).isEmpty(), "Tailscale off: typed");
    }

    @Test
    void aLoginsTextNeverHoldsThePasswordAndWipeZeroesIt() {
        char[] pw = "made up 7731".toCharArray();
        PiLogin l = new PiLogin(" roveralpha ", 22, " admin ", pw);
        assertEquals("admin@roveralpha", l.toString());
        assertTrue(l.hasPassword());
        byte[] line = l.sudoLine();
        assertEquals("made up 7731\n", new String(line, java.nio.charset.StandardCharsets.UTF_8));
        PiLogin.wipe(line);
        assertArrayEquals(new byte[line.length], line);
        l.wipe();
        assertArrayEquals(new char[pw.length], pw);
        assertFalse(l.hasPassword());
        assertEquals("admin@192.0.2.26:2222", new PiLogin("192.0.2.26", 2222, "admin", new char[0]).toString());
    }
}
