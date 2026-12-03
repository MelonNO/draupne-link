package de.droiddrone.rover.pi.health;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs a system program for the Pi's parts (vcgencmd, the clock alarm, halt). The rover program runs as a plain user
 * service, so what needs root (the clock alarm, halt) goes through a small helper the system install provides - never
 * a password, never sudo from Java. Tests give a made-up runner. Never called on the stick or video threads.
 */
public interface CommandRunner {
    /** What a run gave: its exit code (-1: it did not start or timed out) and its output (stdout and stderr). */
    record Result(int exit, String out) {
        public boolean ok() {
            return exit == 0;
        }
    }

    Result run(List<String> command, long timeoutMs);

    /** Runs nothing, ever (a virtual rover on the pilot's PC: no system command, no halt). */
    CommandRunner NONE = (command, timeoutMs) -> new Result(-1, "not run: a virtual rover runs no system command");

    /** The real one: a process, its output read whole, killed at the timeout. */
    CommandRunner SYSTEM = (command, timeoutMs) -> {
        Process p;
        try {
            p = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException | RuntimeException e) { // RuntimeException: an empty command, a refusal - said, never thrown
            return new Result(-1, "did not start: " + e.getMessage());
        }
        try {
            p.getOutputStream().close();
            InputStream in = p.getInputStream();
            byte[] buf = new byte[8192];
            StringBuilder out = new StringBuilder();
            long end = System.nanoTime() + timeoutMs * 1_000_000L;
            while (System.nanoTime() < end) {
                int n = in.available() > 0 ? in.read(buf) : 0;
                if (n > 0) {
                    if (out.length() < 65536) out.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                } else if (!p.isAlive()) {
                    int rest;
                    while ((rest = in.read(buf)) > 0) if (out.length() < 65536) out.append(new String(buf, 0, rest, StandardCharsets.UTF_8));
                    return new Result(p.exitValue(), out.toString());
                } else {
                    p.waitFor(20, TimeUnit.MILLISECONDS);
                }
            }
            p.descendants().forEach(ProcessHandle::destroyForcibly);
            p.destroyForcibly();
            return new Result(-1, out + " (timed out after " + timeoutMs + " ms)");
        } catch (IOException e) {
            p.destroyForcibly();
            return new Result(-1, "read: " + e.getMessage());
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            return new Result(-1, "interrupted");
        }
    };
}
