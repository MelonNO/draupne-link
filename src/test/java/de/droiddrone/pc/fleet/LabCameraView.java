package de.droiddrone.pc.fleet;

import java.awt.image.BufferedImage;

/**
 * The SITL lab's camera picture (de.droiddrone.pc.sitl.SitlCamera): the virtual drones' world ({@link Scene}, the
 * same one every virtual drone flies in) seen from a SITL drone - where it is and how it is tilted - through a camera
 * tilted up on the drone as an FPV camera is. Only the lab uses it (test sources).
 */
public final class LabCameraView {
    /** The camera's uptilt on the drone, degrees: level flight looks a little over the horizon, forward flight ahead. */
    public static final double TILT_DEG = 15;

    private final Scene scene;
    /** The other drones to show: each {north, east, height, roll, pitch, heading} (the real ground only). */
    private volatile java.util.function.Supplier<java.util.List<double[]>> others = java.util.List::of;
    /** The real ground at the lab's place; null: the virtual drones' world. */
    private final LabGround ground;

    public LabCameraView(String name) {
        this(name, null);
    }

    /** ground: the real ground ({@link LabGround#build}), or null for the virtual drones' world. */
    public LabCameraView(String name, LabGround ground) {
        scene = new Scene(name, 1);
        this.ground = ground;
    }

    /** The other drones to draw (Drone setup's FPV drone): each {north, east, height, roll, pitch, heading}. */
    public void setOthers(java.util.function.Supplier<java.util.List<double[]>> others) {
        this.others = others == null ? java.util.List::of : others;
    }

    /**
     * Draws the picture into img (TYPE_INT_RGB).
     * @param north metres north of the world's middle (the lab's place)
     * @param east  metres east of it
     * @param alt   metres over the ground
     * @param rollDeg right wing down +, pitchDeg nose up +, headingDeg from north, clockwise - the drone's, as ArduPilot's ATTITUDE
     */
    public void render(BufferedImage img, double north, double east, double alt, double rollDeg, double pitchDeg, double headingDeg, long nowMs) {
        double[] c = tilted(rollDeg, pitchDeg, headingDeg, TILT_DEG);
        if (ground != null) {
            // the camera a little over the real ground at least (SITL's ground is flat: a drone over a dip "stands" in the air)
            double floor = ground.heightAt(north, east) + Scene.Camera.EYE_M;
            ground.render(img, new Scene.View(north, east, Math.max(alt, floor), c[0], c[1], c[2]), others.get(), nowMs);
            return;
        }
        scene.render(img, new Scene.View(north, east, Math.max(0, alt), c[0], c[1], c[2]), nowMs, null);
    }

    /**
     * The camera's roll, pitch and heading (degrees) when it sits on a drone at these angles, tilted up by tiltDeg on
     * it: the drone's rotation (yaw, pitch, roll - aerospace order, north-east-down) applied to the camera's own axes.
     */
    public static double[] tilted(double rollDeg, double pitchDeg, double headingDeg, double tiltDeg) {
        double fi = Math.toRadians(rollDeg), th = Math.toRadians(pitchDeg), psi = Math.toRadians(headingDeg), t = Math.toRadians(tiltDeg);
        double cf = Math.cos(fi), sf = Math.sin(fi), ct = Math.cos(th), st = Math.sin(th), cp = Math.cos(psi), sp = Math.sin(psi);
        // body (forward, right, down) -> world (north, east, down)
        double[][] r = {
                {ct * cp, sf * st * cp - cf * sp, cf * st * cp + sf * sp},
                {ct * sp, sf * st * sp + cf * cp, cf * st * sp - sf * cp},
                {-st, sf * ct, cf * ct}};
        double[] fwd = mul(r, new double[]{Math.cos(t), 0, -Math.sin(t)});
        double[] right = mul(r, new double[]{0, 1, 0});
        double heading = Math.toDegrees(Math.atan2(fwd[1], fwd[0]));
        double pitch = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, -fwd[2]))));
        double h = Math.toRadians(heading);
        double[] right0 = {-Math.sin(h), Math.cos(h), 0};
        double[] down0 = cross(fwd, right0);
        double roll = Math.toDegrees(Math.atan2(dot(right, down0), dot(right, right0)));
        return new double[]{roll, pitch, (heading + 360) % 360};
    }

    private static double[] mul(double[][] m, double[] v) {
        return new double[]{m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2], m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2],
                m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2]};
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    private static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }
}
