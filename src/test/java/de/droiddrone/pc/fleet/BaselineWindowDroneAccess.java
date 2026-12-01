package de.droiddrone.pc.fleet;

/**
 * 2026-11-30 baseline (area A): what the baseline window scenes read of a made-up drone that its Readout doesn't say -
 * the phone's battery as the phone reports it, and its place. Read only.
 */
public final class BaselineWindowDroneAccess {
    private BaselineWindowDroneAccess() {
    }

    /** The phone's battery in % as the made-up phone reports it now. */
    public static int phonePercent(VirtualDrone d) {
        return d.phoneBatteryPercent();
    }

    /** Where its flight controller has it now: {lat, lon}. */
    public static double[] place(VirtualDrone d) {
        return new double[]{d.fc.latDeg(), d.fc.lonDeg()};
    }

    /** Its ground speed (km/h) and height (m) as its flight controller has them. */
    public static double speedKmh(VirtualDrone d) {
        return d.fc.groundSpeedMs() * 3.6;
    }

    public static double altitudeM(VirtualDrone d) {
        return d.fc.altitudeM();
    }

    /** Its pack's voltage. */
    public static double volts(VirtualDrone d) {
        return d.fc.volts();
    }
}
