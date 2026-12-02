package de.droiddrone.rover.pi.health;

import java.io.IOException;

/** The rover's router, read only: what its mobile link does now. Blocking; RouterWatch calls it on its own thread. */
public interface RouterApi {
    /**
     * One reading of the primary modem.
     * @param connected the modem's data connection is up
     * @param rssi      dBm, RoverParkWire.Router.NONE when not known (also rsrp dBm, rsrq dB, sinr dB)
     * @param network   RoverParkWire.Router.NET_*
     * @param txBytes   the modem's byte counters as it reports them (-1: not known)
     */
    record Reading(boolean connected, int rssi, int rsrp, int rsrq, int sinr, int network, String operator, long txBytes,
                   long rxBytes) {}

    Reading read() throws IOException;

    /** No user or password in the Pi's settings: nothing is asked. */
    final class NoCredentials extends IOException {
        public NoCredentials() {
            super("no router user in the Pi's settings");
        }
    }

    /** The router refused the login (wrong user or password, or no rights). */
    final class LoginRefused extends IOException {
        public LoginRefused(String why) {
            super(why);
        }
    }
}
