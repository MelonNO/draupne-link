package de.droiddrone.pc.rover.track;

import java.util.Random;

/**
 * Round 5 (T): made-up camera pictures for the tracker's tests - a large textured world (smooth blobs of several sizes,
 * as grass, gravel and shadows give), a textured target (a dark body, a light window, two wheels, a stripe) on it, a
 * camera that looks at any point with any zoom, an optional flat grey bar over the target (something passing in front),
 * and sensor noise. Grey pictures of the tracker's own size.
 */
final class SyntheticScene {
    static final int WORLD_W = 2048, WORLD_H = 1024, TEX = 64;
    final int width, height;
    private final byte[] world = new byte[WORLD_W * WORLD_H];
    private final byte[] target = new byte[TEX * TEX];
    double noiseSigma = 8;

    SyntheticScene(int width, int height, long seed) {
        this.width = width;
        this.height = height;
        Random rnd = new Random(seed);
        float[] acc = new float[WORLD_W * WORLD_H];
        for (int cell : new int[]{128, 32, 8, 2}) {
            int gw = WORLD_W / cell + 2, gh = WORLD_H / cell + 2;
            float[] g = new float[gw * gh];
            for (int i = 0; i < g.length; i++) g[i] = rnd.nextFloat();
            float amp = cell >= 32 ? 1f : cell == 8 ? 0.7f : 0.4f;
            for (int y = 0; y < WORLD_H; y++) {
                for (int x = 0; x < WORLD_W; x++) {
                    float fx = x / (float) cell, fy = y / (float) cell;
                    int ix = (int) fx, iy = (int) fy;
                    float u = fx - ix, v = fy - iy;
                    float a0 = g[iy * gw + ix], a1 = g[iy * gw + ix + 1], b0 = g[(iy + 1) * gw + ix], b1 = g[(iy + 1) * gw + ix + 1];
                    acc[y * WORLD_W + x] += amp * ((a0 * (1 - u) + a1 * u) * (1 - v) + (b0 * (1 - u) + b1 * u) * v);
                }
            }
        }
        for (int i = 0; i < acc.length; i++) world[i] = (byte) Math.max(0, Math.min(255, (int) (acc[i] / 3.1f * 255)));
        for (int y = 0; y < TEX; y++) {
            for (int x = 0; x < TEX; x++) {
                int v = 60 + rnd.nextInt(30);
                if (y > 10 && y < 30 && x > 12 && x < 52) v = 200 + rnd.nextInt(40);
                if (sq(x - 17) + sq(y - 52) < 50 || sq(x - 47) + sq(y - 52) < 50) v = 20;
                if (Math.abs(x - 32) < 2) v = 240;
                target[y * TEX + x] = (byte) v;
            }
        }
    }

    private static int sq(int v) {
        return v * v;
    }

    /**
     * The picture from a camera looking at world point (camX, camY) with this zoom (world pixels a picture pixel: 1 /
     * zoom), the target's centre at (tx, ty) and half side hs in world pixels; covered: a grey bar over it.
     */
    GreyPicture picture(double camX, double camY, double zoom, double tx, double ty, double hs, boolean covered, int seed, long atMs) {
        byte[] f = new byte[width * height];
        for (int y = 0; y < height; y++) {
            double wy = camY + (y - height / 2.0) / zoom;
            for (int x = 0; x < width; x++) {
                double wx = camX + (x - width / 2.0) / zoom;
                double u = (wx - tx) / (2 * hs) + 0.5, w = (wy - ty) / (2 * hs) + 0.5;
                int v;
                if (u >= 0 && u < 1 && w >= 0 && w < 1) v = target[(int) (w * TEX) * TEX + (int) (u * TEX)] & 255;
                else v = world[Math.floorMod((int) wy, WORLD_H) * WORLD_W + Math.floorMod((int) wx, WORLD_W)] & 255;
                f[y * width + x] = (byte) v;
            }
        }
        if (covered) {
            double[] b = box(camX, camY, zoom, tx, ty, hs);
            for (int y = (int) Math.max(0, b[1] - b[2]); y < Math.min(height, b[1] + b[2]); y++)
                for (int x = (int) Math.max(0, b[0] - b[2]); x < Math.min(width, b[0] + b[2]); x++) f[y * width + x] = (byte) 128;
        }
        Random r = new Random(seed);
        for (int i = 0; i < f.length; i++) {
            int v = (f[i] & 255) + (int) Math.round(r.nextGaussian() * noiseSigma);
            f[i] = (byte) Math.max(0, Math.min(255, v));
        }
        return new GreyPicture(f, width, height, atMs, -1);
    }

    /** Where the target is in that picture: centre x, y and side, picture pixels. */
    double[] box(double camX, double camY, double zoom, double tx, double ty, double hs) {
        return new double[]{width / 2.0 + (tx - camX) * zoom, height / 2.0 + (ty - camY) * zoom, 2 * hs * zoom};
    }
}
