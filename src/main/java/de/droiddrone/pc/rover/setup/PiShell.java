package de.droiddrone.pc.rover.setup;

import java.io.IOException;
import java.io.InputStream;

/**
 * Rover round 8: commands on a rover's Pi over one logged-in SSH connection ({@link SshShell}). Every command ends in
 * its time or with {@link Broken}: a dead network never hangs the setup page.
 */
public interface PiShell extends AutoCloseable {
    /** What a command said: its exit code, its output and its error output. */
    record Answer(int exit, String out, String err) {
        public boolean ok() {
            return exit == 0;
        }

        /** The value of a "KEY=value" line of the output, or "" when there is none. */
        public String value(String key) {
            for (String l : out.split("\n")) {
                String t = l.strip();
                if (t.startsWith(key + "=")) return t.substring(key.length() + 1);
            }
            return "";
        }

        /** The last non-empty line of the error output, else of the output ("" when both are empty). */
        public String lastWords() {
            for (String s : new String[]{err, out}) {
                String[] lines = s.split("\n");
                for (int i = lines.length - 1; i >= 0; i--) if (!lines[i].isBlank()) return lines[i].strip();
            }
            return "";
        }
    }

    /** The connection broke (or the Pi stopped answering) while a command ran. */
    final class Broken extends IOException {
        public Broken(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** A command did not end in its time. */
    final class TimedOut extends IOException {
        public TimedOut(String message) {
            super(message);
        }
    }

    /**
     * Runs a command (a line for the login user's shell) with this input (null: none - the command reads its end at
     * once), waiting at most timeoutMs. The input is read on a thread of its own and never kept.
     */
    Answer run(String command, InputStream input, long timeoutMs) throws IOException;

    @Override
    void close();
}
