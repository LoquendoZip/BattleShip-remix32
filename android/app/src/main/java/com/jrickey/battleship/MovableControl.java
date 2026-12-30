package com.jrickey.battleship;

import android.view.MotionEvent;

/**
 * On-screen control that the touch layout editor can move. Positions are pixels inside the area it can move in.
 */
interface MovableControl {
    /** @return name of the control in the saved layout */
    String key();

    float leftPx();

    float topPx();

    /** @return width of the area minus the width of the control */
    int freeWidthPx();

    /** @return height of the area minus the height of the control */
    int freeHeightPx();

    /** @return pointer position inside the area, from an event that this control received */
    float pointerXPx(MotionEvent ev, int pointerIndex);

    float pointerYPx(MotionEvent ev, int pointerIndex);

    /** @return whether a touch there grabs the control */
    boolean isGrabbedAt(float xPx, float yPx);

    /** Resizes and moves the control to where the layout wants it. */
    void place(TouchLayout layout, int percent);

    /** Lets go of the control, as if the finger was lifted. Does nothing when it is not pressed. */
    void release();
}
