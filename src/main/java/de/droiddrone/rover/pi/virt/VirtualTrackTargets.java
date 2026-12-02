package de.droiddrone.rover.pi.virt;

/**
 * Round 5 (T): something in the virtual rover's camera picture to lock the tracking onto (DEMO): a small orange cart
 * with a black and white board on its side, driving to and fro across the view 15 m north of the start - straight
 * ahead of the rover as DEMO starts it - 6 m each way, at up to 1.5 m/s (5.7 deg/s seen from the start). Drawn over the
 * scene VirtualRoverCamera renders, with the same camera (place, aim, field of view): A on it, and the gimbal follows
 * it. Plain Java, no AWT.
 */
public final class VirtualTrackTargets {
    private VirtualTrackTargets() {
    }

    /** The cart's track: north of the start, m; its reach east and west, m; one to-and-fro, ms. */
    public static final double CART_N = 15, CART_REACH = 6;
    public static final long CART_PERIOD_MS = 25_000;
    /** The cart's size, m. */
    public static final double CART_W = 2.0, CART_H = 1.5;

    /** Where the cart is at this time (ms on any steady clock): {north, east} of the start, m. */
    public static double[] cart(long ms) {
        double phase = 2 * Math.PI * Math.floorMod(ms, CART_PERIOD_MS) / CART_PERIOD_MS;
        return new double[]{CART_N, CART_REACH * Math.sin(phase)};
    }

    /**
     * Draws the cart into px (0xRRGGBB, w x h) as seen by VirtualRoverCamera.render's camera at (camN, camE, camH) m
     * looking along yawDeg (0 north, + right) and pitchDeg (+ up), hfovDeg wide, at time ms.
     */
    public static void draw(int[] px, int w, int h, double camN, double camE, double camH, double yawDeg, double pitchDeg, double hfovDeg, long ms) {
        double[] c = cart(ms);
        double fy = Math.toRadians(yawDeg), pt = Math.toRadians(Math.max(-89.5, Math.min(89.5, pitchDeg)));
        double fN = Math.cos(pt) * Math.cos(fy), fE = Math.cos(pt) * Math.sin(fy), fZ = Math.sin(pt);
        double rN = -Math.sin(fy), rE = Math.cos(fy);
        double uN = -Math.sin(pt) * Math.cos(fy), uE = -Math.sin(pt) * Math.sin(fy), uZ = Math.cos(pt);
        double tx = Math.tan(Math.toRadians(hfovDeg) / 2), ty = tx * h / w;
        double dN = c[0] - camN, dE = c[1] - camE;
        double fwd = dN * fN + dE * fE + (CART_H / 2 - camH) * fZ;
        if (fwd < 1) return; // behind the camera or at it
        double right = dN * rN + dE * rE;
        double up = dN * uN + dE * uE + (CART_H / 2 - camH) * uZ;
        double sx = w / 2.0 * (1 + right / (fwd * tx)), sy = h / 2.0 * (1 - up / (fwd * ty));
        double halfW = CART_W / 2 / (fwd * tx) * w / 2.0, halfH = CART_H / 2 / (fwd * ty) * h / 2.0;
        int x0 = (int) Math.round(sx - halfW), x1 = (int) Math.round(sx + halfW);
        int y0 = (int) Math.round(sy - halfH), y1 = (int) Math.round(sy + halfH);
        double fog = 1 - Math.exp(-fwd / 140);
        for (int y = Math.max(0, y0); y <= Math.min(h - 1, y1); y++) {
            double v = (y - y0) / (double) Math.max(1, y1 - y0); // 0 top .. 1 bottom
            for (int x = Math.max(0, x0); x <= Math.min(w - 1, x1); x++) {
                double u = (x - x0) / (double) Math.max(1, x1 - x0); // 0 left .. 1 right
                px[y * w + x] = VirtualRoverCamera.mix(colour(u, v), VirtualRoverCamera.HAZE, fog);
            }
        }
    }

    /** The cart's look at (u across, v down) on its side, 0..1: orange body, a 4 x 2 black and white board, dark wheels. */
    static int colour(double u, double v) {
        if (v > 0.8) { // the wheels under the body
            boolean wheel = Math.abs(u - 0.2) < 0.12 || Math.abs(u - 0.8) < 0.12;
            return wheel ? 0x1c1c1c : 0x3a3a30;
        }
        if (u > 0.12 && u < 0.88 && v > 0.12 && v < 0.62) {
            int col = (int) ((u - 0.12) / 0.76 * 4), row = (int) ((v - 0.12) / 0.5 * 2);
            return (col + row) % 2 == 0 ? 0xf4f4f0 : 0x161616;
        }
        return v < 0.05 ? 0xffb347 : 0xf07a18;
    }
}
