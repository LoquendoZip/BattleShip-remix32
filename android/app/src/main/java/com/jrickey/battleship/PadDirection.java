package com.jrickey.battleship;

/**
 * Turns a touch on a round pad into one of its eight directions.
 */
final class PadDirection {
    /** Distance from the centre, as a fraction of the pad size, where no direction is pressed. */
    private static final float DEAD_ZONE = 0.16f;
    /** An axis is pressed when it has at least this fraction of the other one; it leaves 24 degrees for each diagonal. */
    private static final float DIAGONAL_RATIO = 0.65f;

    private PadDirection() {
    }

    /** @return -1 for left, 1 for right, 0 for neither; offsets are measured from the pad centre */
    static int horizontal(float dx, float dy, float padSize) {
        return isInDeadZone(dx, dy, padSize) ? 0 : pressedSign(dx, dy);
    }

    /** @return -1 for up, 1 for down, 0 for neither */
    static int vertical(float dx, float dy, float padSize) {
        return isInDeadZone(dx, dy, padSize) ? 0 : pressedSign(dy, dx);
    }

    private static boolean isInDeadZone(float dx, float dy, float padSize) {
        return Math.hypot(dx, dy) < padSize * DEAD_ZONE;
    }

    private static int pressedSign(float along, float across) {
        return Math.abs(along) > Math.abs(across) * DIAGONAL_RATIO ? (int) Math.signum(along) : 0;
    }
}
