package de.droiddrone.pc.rover.track;

/**
 * Round 5 (T): one picture for the tracker - its brightness only, one byte a pixel, row after row, at the tracker's
 * size (a copy scaled down from the decoded picture, never the screen's buffer).
 *
 * @param grey   width * height bytes, 0 black .. 255 white
 * @param atMs   when it was taken from the video (MonoClock ms)
 * @param ageMs  how old the picture already was then: from the camera to this PC (-1: not known)
 */
public record GreyPicture(byte[] grey, int width, int height, long atMs, int ageMs) {
    public GreyPicture {
        if (width <= 0 || height <= 0 || grey == null || grey.length < width * height)
            throw new IllegalArgumentException("picture " + width + " x " + height);
    }

    /** From 0xRRGGBB pixels (tests, the virtual camera): the brightness as the video's luma weighs it (BT.601). */
    public static GreyPicture fromRgb(int[] rgb, int width, int height, long atMs, int ageMs) {
        byte[] g = new byte[width * height];
        for (int i = 0; i < g.length; i++) {
            int c = rgb[i];
            g[i] = (byte) ((((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 150 + (c & 255) * 29) >> 8);
        }
        return new GreyPicture(g, width, height, atMs, ageMs);
    }

    /** Scaled down by whole steps to at most maxWidth across (each output pixel the mean of its block). */
    public GreyPicture atMost(int maxWidth) {
        int step = Math.max(1, (width + maxWidth - 1) / maxWidth);
        if (step == 1) return this;
        int w = width / step, h = height / step;
        byte[] out = new byte[w * h];
        int n = step * step;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sum = 0;
                for (int dy = 0; dy < step; dy++) {
                    int row = (y * step + dy) * width + x * step;
                    for (int dx = 0; dx < step; dx++) sum += grey[row + dx] & 255;
                }
                out[y * w + x] = (byte) (sum / n);
            }
        }
        return new GreyPicture(out, w, h, atMs, ageMs);
    }
}
