package de.droiddrone.pc.rover.setup;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Rover round 8: the login to a rover's Pi as the pilot types it on the Pi install page - its Tailscale name or address,
 * the SSH port, the user and the PASSWORD. The password is the pilot's: kept only here, as characters (never a String),
 * never saved, never logged, never part of a command; {@link #wipe()} zeroes it, and every step wipes the login when it
 * is done. Its bytes go to the SSH library's login and, as {@link #sudoLine()}, to sudo -S on a channel's input only.
 */
public final class PiLogin {
    public final String host;
    public final int port;
    public final String user;
    private final char[] password;

    /** @param password taken as it is (the caller's array is wiped with this login) */
    public PiLogin(String host, int port, String user, char[] password) {
        this.host = host == null ? "" : host.trim();
        this.port = port;
        this.user = user == null ? "" : user.trim();
        this.password = password == null ? new char[0] : password;
    }

    public boolean hasPassword() {
        for (char c : password) if (c != 0) return true;
        return false;
    }

    /** The password's UTF-8 bytes, a fresh array: the caller wipes it ({@link #wipe(byte[])}) once used. */
    byte[] passwordBytes() {
        return utf8(password, false);
    }

    /** The password and a line end, for sudo -S on a channel's input; the caller wipes it once sent. */
    byte[] sudoLine() {
        return utf8(password, true);
    }

    private static byte[] utf8(char[] chars, boolean newline) {
        ByteBuffer b = StandardCharsets.UTF_8.encode(CharBuffer.wrap(chars));
        byte[] out = new byte[b.remaining() + (newline ? 1 : 0)];
        b.get(out, 0, b.remaining());
        if (newline) out[out.length - 1] = '\n';
        if (b.hasArray()) Arrays.fill(b.array(), (byte) 0);
        return out;
    }

    /** Zeroes the password (this login is spent). */
    public void wipe() {
        Arrays.fill(password, '\0');
    }

    public static void wipe(byte[] b) {
        if (b != null) Arrays.fill(b, (byte) 0);
    }

    /** "admin@roveralpha" - never the password. */
    @Override
    public String toString() {
        return user + "@" + host + (port == 22 ? "" : ":" + port);
    }
}
