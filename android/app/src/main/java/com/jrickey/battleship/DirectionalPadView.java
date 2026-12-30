package com.jrickey.battleship;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;

/**
 * Round four-way pad that accepts diagonals. One finger at a time drives it.
 */
final class DirectionalPadView extends View {

    /** Receives the pressed direction, -1 to 1 on each axis with positive Y downward, whenever it changes. */
    interface DirectionListener {
        void onDirectionChanged(int x, int y);
    }

    private static final int NO_POINTER = -1;

    private final int fillColor;
    private final String label;
    private final DirectionListener listener;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();
    private final float strokePx;

    private int activePointerId = NO_POINTER;
    private int directionX;
    private int directionY;

    /**
     * @param label text at the centre, may be empty
     */
    DirectionalPadView(Context ctx, int fillColor, String label, DirectionListener listener) {
        super(ctx);
        this.fillColor = fillColor;
        this.label = label;
        this.listener = listener;
        strokePx = Math.max(2f, 2f * ctx.getResources().getDisplayMetrics().density);
        paint.setTextAlign(Paint.Align.CENTER);
    }

    /** Lets go of the pad, as if the finger was lifted. */
    void release() {
        activePointerId = NO_POINTER;
        changeDirection(0, 0);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float centre = getWidth() / 2f;
        float radius = centre - strokePx;

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(fillColor);
        canvas.drawCircle(centre, centre, radius, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(strokePx);
        paint.setColor(Color.argb(0xC0, 0xFF, 0xFF, 0xFF));
        canvas.drawCircle(centre, centre, radius, paint);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        paint.setTextSize(radius * 0.5f);
        canvas.drawText(label, centre, centre + radius * 0.18f, paint);
        drawArrows(canvas, centre, radius);
    }

    private void drawArrows(Canvas canvas, float centre, float radius) {
        arrow.rewind();
        arrow.moveTo(centre, centre - radius * 0.82f);
        arrow.lineTo(centre - radius * 0.2f, centre - radius * 0.5f);
        arrow.lineTo(centre + radius * 0.2f, centre - radius * 0.5f);
        arrow.close();
        boolean[] pressed = {directionY < 0, directionX > 0, directionY > 0, directionX < 0};
        for (boolean isPressed : pressed) {
            paint.setAlpha(isPressed ? 0xFF : 0xA0);
            canvas.drawPath(arrow, paint);
            canvas.rotate(90f, centre, centre);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int index = ev.getActionIndex();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                if (activePointerId == NO_POINTER) {
                    activePointerId = ev.getPointerId(index);
                    press(ev.getX(index), ev.getY(index));
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                int active = ev.findPointerIndex(activePointerId);
                if (active >= 0) {
                    press(ev.getX(active), ev.getY(active));
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if (ev.getPointerId(index) == activePointerId) {
                    release();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                release();
                return true;
            default:
                return false;
        }
    }

    private void press(float x, float y) {
        float size = getWidth();
        float dx = x - size / 2f;
        float dy = y - size / 2f;
        changeDirection(PadDirection.horizontal(dx, dy, size), PadDirection.vertical(dx, dy, size));
    }

    private void changeDirection(int x, int y) {
        if (x == directionX && y == directionY) {
            return;
        }
        directionX = x;
        directionY = y;
        listener.onDirectionChanged(x, y);
        invalidate();
    }
}
