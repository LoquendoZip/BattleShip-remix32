package com.jrickey.battleship;

/**
 * Place that the player chose for a control, as fractions (0 to 1) of the room it has to move in. A control stays inside
 * the overlay whatever the screen or the size of the controls becomes.
 */
final class TouchPosition {
    final float x;
    final float y;

    TouchPosition(float x, float y) {
        this.x = clampFraction(x);
        this.y = clampFraction(y);
    }

    /**
     * @param leftPx left edge of the control, may be outside the overlay
     * @param topPx top edge of the control, may be outside the overlay
     * @param freeWidthPx overlay width minus the control width
     * @param freeHeightPx overlay height minus the control height
     * @return the nearest position inside the overlay
     */
    static TouchPosition fromPixels(float leftPx, float topPx, int freeWidthPx, int freeHeightPx) {
        return new TouchPosition(leftPx / Math.max(1, freeWidthPx), topPx / Math.max(1, freeHeightPx));
    }

    int leftPx(int freeWidthPx) {
        return Math.round(x * Math.max(0, freeWidthPx));
    }

    int topPx(int freeHeightPx) {
        return Math.round(y * Math.max(0, freeHeightPx));
    }

    private static float clampFraction(float value) {
        return value > 0f ? Math.min(1f, value) : 0f;
    }
}
