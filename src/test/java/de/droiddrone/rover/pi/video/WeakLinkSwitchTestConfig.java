package de.droiddrone.rover.pi.video;

/** The PC's Config packet as ControlLink.buildConfigPacket writes it, for the tests of other packages. */
public final class WeakLinkSwitchTestConfig {
    private WeakLinkSwitchTestConfig() {}

    public static byte[] config(int w, int h, int fps, int limitMbps) throws Exception {
        return WeakLinkSwitchTest.config(w, h, fps, limitMbps);
    }
}
