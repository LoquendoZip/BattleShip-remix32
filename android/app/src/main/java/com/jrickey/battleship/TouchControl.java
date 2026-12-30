package com.jrickey.battleship;

import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * A button or pad of the overlay, with the rules that place it.
 */
final class TouchControl implements MovableControl {
    private final TouchControlSpec spec;
    private final View view;
    /** Text that scales with the control, or null. */
    private final TextView label;
    private final float labelSp;
    private Runnable releaseAction = () -> { };

    TouchControl(TouchControlSpec spec, View view, TextView label, float labelSp) {
        this.spec = spec;
        this.view = view;
        this.label = label;
        this.labelSp = labelSp;
    }

    View view() {
        return view;
    }

    void setReleaseAction(Runnable action) {
        releaseAction = action;
    }

    @Override
    public String key() {
        return spec.key;
    }

    @Override
    public float leftPx() {
        return view.getLeft();
    }

    @Override
    public float topPx() {
        return view.getTop();
    }

    @Override
    public int freeWidthPx() {
        return overlay().getWidth() - view.getWidth();
    }

    @Override
    public int freeHeightPx() {
        return overlay().getHeight() - view.getHeight();
    }

    @Override
    public float pointerXPx(MotionEvent ev, int pointerIndex) {
        return view.getLeft() + ev.getX(pointerIndex);
    }

    @Override
    public float pointerYPx(MotionEvent ev, int pointerIndex) {
        return view.getTop() + ev.getY(pointerIndex);
    }

    @Override
    public boolean isGrabbedAt(float xPx, float yPx) {
        return true;
    }

    @Override
    public void place(TouchLayout layout, int percent) {
        boolean shown = !spec.extra || layout.hasExtraButtons();
        if (!shown) {
            release();
        }
        view.setVisibility(shown ? View.VISIBLE : View.GONE);

        int overlayWidth = overlay().getWidth();
        int overlayHeight = overlay().getHeight();
        if (overlayWidth <= 0 || overlayHeight <= 0) {
            return;
        }
        float density = view.getResources().getDisplayMetrics().density;
        int diameter = spec.diameterPx(percent, density);
        TouchPosition moved = layout.positionOf(spec.key);
        FrameLayout.LayoutParams params =
            new FrameLayout.LayoutParams(diameter, diameter, Gravity.TOP | Gravity.LEFT);
        params.leftMargin = moved != null
            ? moved.leftPx(overlayWidth - diameter) : spec.defaultLeftPx(overlayWidth, percent, density);
        params.topMargin = moved != null
            ? moved.topPx(overlayHeight - diameter) : spec.defaultTopPx(overlayHeight, percent, density);
        view.setLayoutParams(params);
        if (label != null) {
            label.setTextSize(labelSp * percent / 100f);
        }
    }

    @Override
    public void release() {
        releaseAction.run();
    }

    private View overlay() {
        return (View) view.getParent();
    }
}
