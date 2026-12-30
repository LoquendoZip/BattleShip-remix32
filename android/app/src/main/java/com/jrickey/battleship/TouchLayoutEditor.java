package com.jrickey.battleship;

import android.content.Context;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Map;

/**
 * Edit mode of the touch controls. The player drags the controls, turns the extra buttons on or off and resets the
 * places on a draft; OK saves it and Cancel drops it. The game gets no input from the controls meanwhile.
 */
final class TouchLayoutEditor {

    /** Overlay that shows the layouts. */
    interface Host {
        void showLayout(TouchLayout layout);

        void releaseControls();

        int scalePercent();
    }

    /** Finger that holds a control, and where on the control it is. */
    private static final class Grab {
        final int pointerId;
        final float offsetX;
        final float offsetY;

        Grab(int pointerId, float offsetX, float offsetY) {
            this.pointerId = pointerId;
            this.offsetX = offsetX;
            this.offsetY = offsetY;
        }
    }

    private static final int BAR_HEIGHT_DP = 36;
    /** In dp, not sp: a large system font must not push OK out of the bar. */
    private static final float BAR_TEXT_DP = 13f;

    private final Host host;
    private final TouchLayoutStore store;
    private final View bar;
    private TextView extraButtonsToggle;
    private final Map<MovableControl, Grab> grabs = new HashMap<>();

    private TouchLayout saved;
    /** Layout being edited, or null outside edit mode. */
    private TouchLayout draft;

    /**
     * @param root overlay root, where the editor puts its bar above the controls
     */
    TouchLayoutEditor(Context ctx, FrameLayout root, TouchLayoutStore store, Host host) {
        this.host = host;
        this.store = store;
        saved = store.load();
        bar = buildBar(ctx);
        bar.setVisibility(View.GONE);
        root.addView(bar, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(ctx, BAR_HEIGHT_DP)));
        moveBarTo(Gravity.BOTTOM);
    }

    boolean isEditing() {
        return draft != null;
    }

    TouchLayout currentLayout() {
        return isEditing() ? draft : saved;
    }

    void begin() {
        if (isEditing()) {
            return;
        }
        host.releaseControls();
        draft = saved.copy();
        moveBarTo(Gravity.BOTTOM);
        bar.setVisibility(View.VISIBLE);
        showDraft();
    }

    void cancel() {
        if (isEditing()) {
            finish();
        }
    }

    private void confirm() {
        if (!isEditing()) {
            return;
        }
        saved = draft;
        store.save(saved);
        finish();
    }

    private void finish() {
        draft = null;
        grabs.clear();
        bar.setVisibility(View.GONE);
        host.showLayout(saved);
    }

    /** Moves the bar to the other edge, so the player can reach the controls under it. */
    private void switchBarEdge() {
        boolean atBottom = (barParams().gravity & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM;
        moveBarTo(atBottom ? Gravity.TOP : Gravity.BOTTOM);
    }

    private void moveBarTo(int verticalGravity) {
        FrameLayout.LayoutParams params = barParams();
        params.gravity = verticalGravity | Gravity.CENTER_HORIZONTAL;
        bar.setLayoutParams(params);
    }

    private FrameLayout.LayoutParams barParams() {
        return (FrameLayout.LayoutParams) bar.getLayoutParams();
    }

    private void toggleExtraButtons() {
        draft.setExtraButtons(!draft.hasExtraButtons());
        showDraft();
    }

    private void resetPositions() {
        draft.resetPositions();
        showDraft();
    }

    private void showDraft() {
        grabs.clear();
        extraButtonsToggle.setText(draft.hasExtraButtons() ? "Extra buttons: ON" : "Extra buttons: OFF");
        host.showLayout(draft);
    }

    /**
     * Drags a control. Call only in edit mode, with every touch the control gets.
     *
     * @return true, the touch never reaches the game
     */
    boolean onControlTouch(MovableControl control, MotionEvent ev) {
        int index = ev.getActionIndex();
        Grab grab = grabs.get(control);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                if (grab == null) {
                    grab(control, ev, index);
                }
                break;
            case MotionEvent.ACTION_MOVE:
                int held = grab == null ? -1 : ev.findPointerIndex(grab.pointerId);
                if (held >= 0) {
                    drag(control, grab, control.pointerXPx(ev, held), control.pointerYPx(ev, held));
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if (grab != null && grab.pointerId == ev.getPointerId(index)) {
                    grabs.remove(control);
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                grabs.remove(control);
                break;
            default:
                break;
        }
        return true;
    }

    private void grab(MovableControl control, MotionEvent ev, int index) {
        float x = control.pointerXPx(ev, index);
        float y = control.pointerYPx(ev, index);
        if (control.isGrabbedAt(x, y)) {
            grabs.put(control, new Grab(ev.getPointerId(index), x - control.leftPx(), y - control.topPx()));
        }
    }

    private void drag(MovableControl control, Grab grab, float x, float y) {
        draft.move(control.key(), TouchPosition.fromPixels(
            x - grab.offsetX, y - grab.offsetY, control.freeWidthPx(), control.freeHeightPx()));
        control.place(draft, host.scalePercent());
    }

    private View buildBar(Context ctx) {
        LinearLayout row = new LinearLayout(ctx);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(Color.argb(0xD0, 0x20, 0x20, 0x20));
        // Taps between the buttons must not grab the control under the bar.
        row.setClickable(true);
        addAction(ctx, row, "Move bar", this::switchBarEdge);
        extraButtonsToggle = addAction(ctx, row, "Extra buttons: OFF", this::toggleExtraButtons);
        addAction(ctx, row, "Reset", this::resetPositions);
        addAction(ctx, row, "Cancel", this::cancel);
        addAction(ctx, row, "OK", this::confirm);

        HorizontalScrollView scroller = new HorizontalScrollView(ctx);
        scroller.addView(row, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return scroller;
    }

    private static TextView addAction(Context ctx, LinearLayout row, String text, Runnable action) {
        TextView button = addText(ctx, row, text);
        button.setTextColor(Color.WHITE);
        button.setBackgroundColor(Color.argb(0xFF, 0x23, 0x55, 0x91));
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) button.getLayoutParams();
        params.leftMargin = dp(ctx, 4);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private static TextView addText(Context ctx, LinearLayout row, String text) {
        TextView view = new TextView(ctx);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, BAR_TEXT_DP);
        view.setSingleLine(true);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(ctx, 10), 0, dp(ctx, 10), 0);
        row.addView(view, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return view;
    }

    private static int dp(Context ctx, int dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }
}
