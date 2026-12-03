package de.droiddrone.pc.rover.setup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Rover round 8: this PC's SSH key for the Pi (install step 1), so later updates and the scripts in tools\rover
 * (Windows' ssh.exe, key login) need no password. The public key is read from the .ssh folder as the Pi card does
 * ({@link PiCard#publicKey}); with none there, one is made with Windows' own ssh-keygen (ed25519, no passphrase: the
 * scripts run without a prompt) - the file's rights are then ssh-keygen's own, as ssh.exe wants them.
 */
public final class PcSshKey {
    /** Makes a key pair at this private key file (its .pub beside it); true when made. */
    public interface Maker {
        boolean make(Path privateKey) throws IOException, InterruptedException;
    }

    private final Path sshDir;
    private final Maker maker;

    public PcSshKey(Path sshDir, Maker maker) {
        this.sshDir = sshDir;
        this.maker = maker;
    }

    /** This PC's: ~/.ssh, ssh-keygen. */
    public static PcSshKey ofThisPc() {
        return new PcSshKey(Path.of(System.getProperty("user.home"), ".ssh"), PcSshKey::sshKeygen);
    }

    /** The public key (one line), made when there is none; null when there is none and none could be made. */
    public String get() throws InterruptedException {
        String k = PiCard.publicKey(sshDir);
        if (k != null) return k;
        Path priv = sshDir.resolve("id_ed25519");
        if (Files.exists(priv)) return null; // a private key without its .pub: never overwritten
        try {
            Files.createDirectories(sshDir);
            if (!maker.make(priv)) return null;
        } catch (IOException e) {
            return null;
        }
        return PiCard.publicKey(sshDir);
    }

    /** Windows' own ssh-keygen (else one on PATH): ed25519, an empty passphrase, quiet. */
    static boolean sshKeygen(Path privateKey) throws IOException, InterruptedException {
        Path exe = Path.of(System.getenv().getOrDefault("SystemRoot", "C:\\Windows"), "System32", "OpenSSH", "ssh-keygen.exe");
        String tool = Files.isRegularFile(exe) ? exe.toString() : "ssh-keygen";
        Process p;
        try {
            p = new ProcessBuilder(List.of(tool, "-q", "-t", "ed25519", "-N", "", "-C", "draupne-link", "-f", privateKey.toString()))
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {
            return false; // no ssh-keygen
        }
        p.getOutputStream().close();
        if (!p.waitFor(60, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            return false;
        }
        return p.exitValue() == 0 && Files.isRegularFile(Path.of(privateKey + ".pub"));
    }
}
