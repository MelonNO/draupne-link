package de.droiddrone.pc.setup;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): the board's turn as Betaflight applies it to a reading (sensors/boardalignment.c:
 * buildRotationMatrix, then the transposed matrix times the reading), for the turns the orientation check writes.
 */
class BoardTurnTest {
    /** Betaflight's own sums for roll, pitch 0 and yaw in degrees: the reading turned. */
    private static double[] betaflight(int rollDeg, int yawDeg, double[] v) {
        double cx = Math.cos(Math.toRadians(rollDeg)), sx = Math.sin(Math.toRadians(rollDeg));
        double cz = Math.cos(Math.toRadians(yawDeg)), sz = Math.sin(Math.toRadians(yawDeg));
        double cy = 1, sy = 0; // pitch 0
        double[][] m = {
                {cz * cy, -cy * sz, sy},
                {sz * cx + cz * sx * sy, cz * cx - sz * sx * sy, -sx * cy},
                {sz * sx - cz * cx * sy, cz * sx + sz * cx * sy, cy * cx}};
        return new double[]{m[0][0] * v[0] + m[1][0] * v[1] + m[2][0] * v[2],
                m[0][1] * v[0] + m[1][1] * v[1] + m[2][1] * v[2],
                m[0][2] * v[0] + m[1][2] * v[1] + m[2][2] * v[2]};
    }

    private static double[] apply(int[][] m, double[] v) {
        double[] r = new double[3];
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) r[i] += m[i][j] * v[j];
        return r;
    }

    @Test
    void everyQuarterTurnFlatOrUpsideDownIsBetaflights() {
        double[][] axes = {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}};
        for (int roll : new int[]{0, 180}) {
            for (int yaw = 0; yaw < 360; yaw += 90) {
                int[][] m = Orientation.boardMatrix(roll, 0, yaw, true);
                for (double[] v : axes) {
                    assertArrayEquals(betaflight(roll, yaw, v), apply(m, v), 1e-9, "roll " + roll + ", yaw " + yaw + ", axis "
                            + java.util.Arrays.toString(v));
                }
            }
        }
    }
}
