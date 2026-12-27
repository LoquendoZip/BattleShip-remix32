package com.jrickey.battleship;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * On-screen touch controls for the SSB64 port.
 *
 * Layout (landscape):
 *   - Left: digital D-pad above a fixed-anchor analog stick.
 *   - Right: A/B face buttons and a four-way C-pad.
 *   - Top-right: L, Z and R; top-left: menu shortcut.
 *
 * Mappings follow the pinned libultraship N64-to-SDL defaults:
 *     A/B/Start = SDL controller buttons A/B/START
 *     L         = SDL controller LEFTSHOULDER
 *     D-pad     = SDL controller DPAD_UP/DOWN/LEFT/RIGHT
 *     C-pad     = SDL controller RIGHTX/RIGHTY axis directions
 *     Z/R       = SDL controller TRIGGERLEFT/TRIGGERRIGHT
 *     Menu      = deferred menu toggle (F1 equivalent)
 *
 * LUS's SDLButtonToAnyMapping picks the virtual gamepad up via the
 * Xbox-360 vendor/product signature attached on the native side
 * (port/android_touch_overlay.cpp); user-configured remappings via the
 * LUS controller menu still apply.
 */
public final class TouchOverlay {

    /** Native methods implemented in port/android_touch_overlay.cpp. */
    public static native void setButton(int sdlButton, boolean down);
    public static native void setAxis(int sdlAxis, int value);
    /** Toggle the LUS menu (deferred to SDL_main, see port/gameloop.cpp). */
    public static native void toggleMenu();
    /** Is the LUS menu currently visible? Polled to hide the overlay so
     *  touches pass through to ImGui. */
    public static native boolean isMenuVisible();
    /** Size of the controls chosen in the port menu, in percent. */
    public static native int getControlsScalePercent();

    /** Trigger-axis convention shared by C++ + Java.
     *
     *  SDL_GameController normalizes our virtual joystick's trigger axes
     *  (a4 = lefttrigger, a5 = righttrigger) from the raw range
     *  -32768..+32767 to the GameController range 0..32767. With that
     *  normalization, raw -32768 = released, raw +32767 = fully pressed.
     *  Sending raw 0 lands the trigger at ~50% pressed — which LUS reads
     *  as N64 Z/R held the entire time. */
    public static final int TRIGGER_RELEASED = -32768;
    public static final int TRIGGER_PRESSED  =  32767;

    /** Convenience helper: pressed-or-released semantics for trigger axes. */
    public static void setTrigger(int sdlAxis, boolean pressed) {
        setAxis(sdlAxis, pressed ? TRIGGER_PRESSED : TRIGGER_RELEASED);
    }

    /** SDL_GameControllerButton mirrors. */
    public static final int SDL_CONTROLLER_BUTTON_A             = 0;
    public static final int SDL_CONTROLLER_BUTTON_B             = 1;
    public static final int SDL_CONTROLLER_BUTTON_START         = 6;

    /** SDL_GameControllerAxis mirrors. Triggers go 0..32767. */
    public static final int SDL_CONTROLLER_AXIS_TRIGGERLEFT     = 4;
    public static final int SDL_CONTROLLER_AXIS_TRIGGERRIGHT    = 5;

    private TouchOverlay() { /* static */ }

    /* Lifecycle handles for uninstall(). The InputManager service and the
     * main-looper Handler both hold strong references to what we register
     * with them — without explicit unregistration the whole overlay View
     * hierarchy leaks on every Activity recreation, and the menu poller
     * keeps firing forever. */
    private static InputManager sInputManager;
    private static InputManager.InputDeviceListener sDeviceListener;
    private static Handler sUiHandler;
    private static Runnable sMenuPoller;

    /** Receives the size of the controls in percent whenever it changes. */
    private interface ScaleListener {
        void onScaleChanged(int percent);
    }

    /** Every resizable control of the installed overlay, and the size they have now. */
    private static final List<ScaleListener> sScaleListeners = new ArrayList<>();
    private static int sAppliedScalePercent = TouchControlsScale.DEFAULT_PERCENT;
    private static boolean sEditMode;
    private static int sPhysicalGamepadCount;

    /** Tear down listeners/pollers registered by install(). Call from the
     *  Activity's onDestroy. */
    public static void uninstall() {
        if (sInputManager != null && sDeviceListener != null) {
            sInputManager.unregisterInputDeviceListener(sDeviceListener);
        }
        sInputManager = null;
        sDeviceListener = null;
        if (sUiHandler != null && sMenuPoller != null) {
            sUiHandler.removeCallbacks(sMenuPoller);
        }
        sUiHandler = null;
        sMenuPoller = null;
        sScaleListeners.clear();
    }

    /**
     * Build the overlay and addContentView() it onto the Activity. Must
     * be called AFTER super.onCreate so SDLActivity has already installed
     * its surface as the root content view.
     */
    public static void install(Activity activity) {
        FrameLayout root = new FrameLayout(activity);
        sScaleListeners.clear();
        sAppliedScalePercent = TouchControlsScale.DEFAULT_PERCENT;
        sEditMode = false;
        sPhysicalGamepadCount = 0;

        // Two sibling layers under `root`, so we can show/hide them
        // independently:
        //
        //   * gameplayLayer — analog stick + face cluster + shoulders + Start.
        //     Hidden when (a) a physical gamepad is paired (the user is
        //     playing with the real pad and the overlay would just steal
        //     touches), or (b) the LUS menu is open (touches need to fall
        //     through to ImGui for menu navigation).
        //
        //   * menuButton — just the hamburger. Auto-hides on the same two
        //     conditions as gameplayLayer: a physical gamepad is in control
        //     (its Select button opens the LUS menu, so the touch shortcut
        //     is redundant), or the menu is already open (taps need to fall
        //     through to ImGui).
        //
        // Both layers now share identical visibility rules — see
        // refreshOverlayVisibility(). They're kept as separate views only
        // because they group logically distinct controls (gameplay vs. menu).
        FrameLayout gameplayLayer = new FrameLayout(activity);
        FrameLayout menuLayer     = new FrameLayout(activity);
        // Each finger must be routed to the child control it actually touches.
        root.setMotionEventSplittingEnabled(true);
        gameplayLayer.setMotionEventSplittingEnabled(true);
        menuLayer.setMotionEventSplittingEnabled(true);

        // Left half of gameplayLayer: analog stick capture region.
        AnalogStickView stick = new AnalogStickView(activity);
        sScaleListeners.add(stick::setScalePercent);
        stick.setLayoutParams(new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout stickHost = new FrameLayout(activity);
        stickHost.addView(stick);
        gameplayLayer.addView(stickHost, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.START | Gravity.FILL_VERTICAL));
        // Pin the stick capture region to the left half of the screen, and
        // re-derive it on every layout. BattleShipActivity survives
        // screenSize/smallestScreenSize config changes (see manifest
        // android:configChanges), so a one-shot width goes stale on a live
        // resize (multi-window, foldable, free-form), leaving the fixed anchor
        // centered in a dead or oversized region. Listening on the parent's
        // layout keeps the half-width correct across resizes; the width guard
        // ignores pre-layout 0-width passes and prevents a re-layout loop.
        gameplayLayer.addOnLayoutChangeListener(
            (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                int half = (right - left) / 2;
                ViewGroup.LayoutParams lp = stickHost.getLayoutParams();
                if (half > 0 && lp.width != half) {
                    lp.width = half;
                    stickHost.setLayoutParams(lp);
                }
                updateSystemGestureExclusion(gameplayLayer);
            });

        // ── Face cluster (right thumb) ──────────────────────────────────
        addBtnButton(activity, gameplayLayer, "A",     SDL_CONTROLLER_BUTTON_A,
                     R.drawable.btn_n64_a, 120,
                     Gravity.BOTTOM | Gravity.END,    24,  60);
        addBtnButton(activity, gameplayLayer, "B",     SDL_CONTROLLER_BUTTON_B,
                     R.drawable.btn_n64_b, TouchControlsScale.B_DIAMETER_DP,
                     Gravity.BOTTOM | Gravity.END,
                     TouchControlsScale.B_MARGIN_END_DP, TouchControlsScale.B_MARGIN_BOTTOM_DP);

        // Start at bottom-center — well away from A to avoid mistaps.
        addBtnButton(activity, gameplayLayer, "Start", SDL_CONTROLLER_BUTTON_START,
                     R.drawable.btn_n64_start, TouchControlsScale.START_DIAMETER_DP,
                     Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, 24);

        // ── Shoulder/trigger row (top-right corner) ─────────────────────
        // L is a digital SDL shoulder; Z and R are trigger axes in LUS's defaults.
        addBtnButton(activity, gameplayLayer, "L", TouchControlsScale.SDL_BUTTON_LEFT_SHOULDER,
                     R.drawable.btn_n64_r, TouchControlsScale.SHOULDER_DIAMETER_DP,
                     Gravity.TOP | Gravity.END, 236, TouchControlsScale.SHOULDER_MARGIN_TOP_DP);
        addAxisButton(activity, gameplayLayer, "Z",
                      SDL_CONTROLLER_AXIS_TRIGGERLEFT,
                      R.drawable.btn_n64_z, TouchControlsScale.SHOULDER_DIAMETER_DP,
                      Gravity.TOP | Gravity.END, 130, TouchControlsScale.SHOULDER_MARGIN_TOP_DP);
        addAxisButton(activity, gameplayLayer, "R",
                      SDL_CONTROLLER_AXIS_TRIGGERRIGHT,
                      R.drawable.btn_n64_r, TouchControlsScale.SHOULDER_DIAMETER_DP,
                      Gravity.TOP | Gravity.END, 24, TouchControlsScale.SHOULDER_MARGIN_TOP_DP);

        // ── Combined four-way D-pad and C-pad ───────────────────────────
        addDirectionalPad(activity, gameplayLayer, "dpad", false,
                           Gravity.TOP | Gravity.START, 24, 104);
        addDirectionalPad(activity, gameplayLayer, "cpad", true,
                           Gravity.TOP | Gravity.END, 300, 150);

        // ── Menu (top-left corner) — lives in its own layer. ────────────
        addMenuButton(activity, menuLayer, R.drawable.btn_n64_menu, 70,
                      Gravity.TOP | Gravity.START, 24, 24);
        addEditButton(activity, gameplayLayer);

        root.addView(gameplayLayer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(menuLayer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT));

        activity.addContentView(root,
            new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        installControllerWatcher(activity, gameplayLayer, menuLayer);
        installMenuVisibilityPoller(root, gameplayLayer, menuLayer);
    }

    /**
     * Single source of truth for overlay visibility. Both layers are hidden
     * when either condition holds:
     *
     *   - a physical gamepad is in control — its buttons replace the on-screen
     *     stick/face cluster, and its Select button opens the LUS menu, so the
     *     hamburger is redundant too; or
     *   - the LUS menu is open — touches must fall through to ImGui, otherwise
     *     the stick area swallows taps on menu items.
     *
     * Idempotent: {@link View#setVisibility} no-ops when the value is
     * unchanged, so this is safe to call every poll tick and on every
     * input-device change.
     */
    static boolean isMenuVisibleSafe() {
        try {
            return isMenuVisible();
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    private static int getControlsScalePercentSafe() {
        try {
            return getControlsScalePercent();
        } catch (UnsatisfiedLinkError e) {
            return TouchControlsScale.DEFAULT_PERCENT;
        }
    }

    /**
     * Applies the size chosen in the port menu to every control. Does nothing while the size is unchanged.
     *
     * @param root overlay root, whose size limits how large the controls may get
     */
    private static void refreshControlsScale(View root) {
        float density = root.getResources().getDisplayMetrics().density;
        int percent = TouchControlsScale.effectivePercent(
            getControlsScalePercentSafe(), root.getWidth() / density, root.getHeight() / density);
        if (percent == sAppliedScalePercent) {
            return;
        }
        sAppliedScalePercent = percent;
        for (ScaleListener listener : sScaleListeners) {
            listener.onScaleChanged(percent);
        }
        Log.i(TAG, "touch controls size: " + percent + "%");
    }

    static boolean isEditMode() { return sEditMode; }

    static boolean areVirtualControlsActive() {
        return sPhysicalGamepadCount == 0;
    }

    private static void updateSystemGestureExclusion(View gameplayLayer) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return;
        }
        int w = gameplayLayer.getWidth();
        int h = gameplayLayer.getHeight();
        if (gameplayLayer.getVisibility() != View.VISIBLE || w <= 0 || h <= 0) {
            gameplayLayer.setSystemGestureExclusionRects(Collections.emptyList());
            return;
        }
        Context ctx = gameplayLayer.getContext();
        int maxEdgeHeightPx = dp(ctx, 200);
        int edgeWidthPx = dp(ctx, 48);
        int leftTop = Math.max(0, (h - maxEdgeHeightPx) / 2);
        int leftBottom = Math.min(h, leftTop + maxEdgeHeightPx);
        Rect leftEdge = new Rect(0, leftTop, Math.min(w, edgeWidthPx), leftBottom);
        int rightTop = Math.max(0, h - maxEdgeHeightPx);
        Rect rightEdge = new Rect(Math.max(0, w - edgeWidthPx), rightTop, w, h);
        gameplayLayer.setSystemGestureExclusionRects(Arrays.asList(leftEdge, rightEdge));
    }

    private static void refreshOverlayVisibility(View gameplayLayer, View menuLayer) {
        boolean menuOpen = isMenuVisibleSafe();
        int vis = (menuOpen || !areVirtualControlsActive()) ? View.GONE : View.VISIBLE;
        boolean changed = gameplayLayer.getVisibility() != vis;
        gameplayLayer.setVisibility(vis);
        menuLayer.setVisibility(vis);
        if (changed) {
            updateSystemGestureExclusion(gameplayLayer);
        }
    }

    /**
     * Poll overlay visibility and the size of the controls on a 100ms cadence. We poll because the menu
     * can close from inside (X button, ESC), not just from our hamburger tap,
     * and neither event pushes a signal to Java. 100ms is cheap and
     * imperceptible. The actual show/hide decision lives in
     * {@link #refreshOverlayVisibility}.
     */
    private static void installMenuVisibilityPoller(View root,
                                                    View gameplayLayer,
                                                    View menuLayer) {
        final Handler ui = new Handler(Looper.getMainLooper());
        Runnable poller = new Runnable() {
            @Override public void run() {
                refreshControlsScale(root);
                refreshOverlayVisibility(gameplayLayer, menuLayer);
                ui.postDelayed(this, 200);
            }
        };
        sUiHandler = ui;
        sMenuPoller = poller;
        ui.postDelayed(poller, 100);
    }

    /**
     * Auto-hide the whole overlay (stick + face buttons AND the menu
     * hamburger) when a physical controller is paired. SDL2's
     * SDLControllerManager reports paired controllers to the native side
     * independently of our virtual joystick, so without this LUS sees two
     * controllers (real + virtual) and the user gets duplicate input.
     *
     * The menu hamburger hides along with the gameplay controls: a paired
     * pad's Select button opens the LUS menu (matching libultraship's
     * default), so the on-screen shortcut is redundant. Both layers share
     * one visibility rule — see {@link #refreshOverlayVisibility}.
     *
     * Detection is via Android's InputManager — we count every device
     * whose source mask includes SOURCE_GAMEPAD or SOURCE_JOYSTICK and
     * isn't the per-app "Virtual" device. logcat tag `ssb64.touch`
     * dumps every enumeration so you can debug missing-pad cases.
     */
    private static final String TAG = "ssb64.touch";

    private static void installControllerWatcher(Activity activity,
                                                 View gameplayLayer,
                                                 View menuLayer) {
        Object svc = activity.getSystemService(Context.INPUT_SERVICE);
        if (!(svc instanceof InputManager)) {
            Log.w(TAG, "InputManager unavailable, overlay always visible");
            return;
        }
        final InputManager im = (InputManager) svc;
        final Handler ui = new Handler(Looper.getMainLooper());

        Runnable refresh = () -> {
            int count = countGamepads();
            sPhysicalGamepadCount = count;
            Log.i(TAG, "controller-watch: gamepads=" + count
                     + " overlay=" + (count > 0 ? "hidden" : "shown"));
            refreshOverlayVisibility(gameplayLayer, menuLayer);
        };

        ui.post(refresh);

        InputManager.InputDeviceListener listener = new InputManager.InputDeviceListener() {
            @Override public void onInputDeviceAdded(int id)   { Log.i(TAG, "input device added id=" + id);   ui.post(refresh); }
            @Override public void onInputDeviceRemoved(int id) { Log.i(TAG, "input device removed id=" + id); ui.post(refresh); }
            @Override public void onInputDeviceChanged(int id) { Log.i(TAG, "input device changed id=" + id); ui.post(refresh); }
        };
        sInputManager = im;
        sDeviceListener = listener;
        im.registerInputDeviceListener(listener, ui);
    }

    private static int countGamepads() {
        int count = 0;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice dev = InputDevice.getDevice(id);
            if (dev == null) continue;
            int sources = dev.getSources();
            boolean isGamepad =
                (sources & InputDevice.SOURCE_GAMEPAD)  == InputDevice.SOURCE_GAMEPAD
             || (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
            // Android's internal "Virtual" device on every app process
            // advertises SOURCE_KEYBOARD only, but some OEM ROMs flag it
            // as SOURCE_GAMEPAD too. Filter by name so a pair-less device
            // doesn't auto-hide the overlay.
            String name = dev.getName();
            boolean isBuiltinVirtual = (name != null) &&
                (name.equalsIgnoreCase("Virtual") || name.startsWith("uinput"));
            Log.d(TAG, "  device id=" + id + " name='" + name + "' sources=0x"
                + Integer.toHexString(sources) + " gamepad=" + isGamepad
                + " builtin=" + isBuiltinVirtual);
            if (isGamepad && !isBuiltinVirtual) count++;
        }
        return count;
    }

    // ── Button factories ────────────────────────────────────────────────
    //
    // Three variants share the same layout + press-feedback path; only
    // the touch handler differs (button / axis / menu-toggle).

    private interface PressAction {
        void onPressed(boolean pressed);
    }

    /** Tracks one pointer per control so another finger cannot activate or release it accidentally. */
    private static void installPressListener(View view, PressAction action) {
        final int[] activePointerId = { -1 };
        view.setOnTouchListener((v, ev) -> {
            if (sEditMode) return handlePositionEditTouch(v, ev);
            int index = ev.getActionIndex();
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN:
                    if (activePointerId[0] < 0
                            && MenuInputPolicy.isPointInside(ev.getX(index), ev.getY(index),
                                                             v.getWidth(), v.getHeight())) {
                        activePointerId[0] = ev.getPointerId(index);
                        action.onPressed(true);
                        setPressedVisuals(v, true);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_POINTER_UP:
                    if (activePointerId[0] == ev.getPointerId(index)) {
                        activePointerId[0] = -1;
                        action.onPressed(false);
                        setPressedVisuals(v, false);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (activePointerId[0] >= 0) {
                        activePointerId[0] = -1;
                        action.onPressed(false);
                        setPressedVisuals(v, false);
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    return activePointerId[0] >= 0;
                default:
                    return activePointerId[0] >= 0;
            }
        });
    }

    /** Plain SDL button — DOWN sets, UP clears. */
    private static void addBtnButton(Context ctx, FrameLayout root,
                                     String label, int sdlButton,
                                     int drawableRes, int diameterDp,
                                     int gravity,
                                     int marginEndDp, int marginVerticalDp) {
        View v = buildButton(ctx, root, label, drawableRes, diameterDp,
                             gravity, marginEndDp, marginVerticalDp);
        installPressListener(v, pressed -> setButton(sdlButton, pressed));
    }

    /** Trigger-axis button using SDL's normalized trigger range. */
    private static void addAxisButton(Context ctx, FrameLayout root,
                                      String label, int sdlAxis,
                                      int drawableRes, int diameterDp,
                                      int gravity,
                                      int marginEndDp, int marginVerticalDp) {
        View v = buildButton(ctx, root, label, drawableRes, diameterDp,
                             gravity, marginEndDp, marginVerticalDp);
        installPressListener(v, pressed -> setTrigger(sdlAxis, pressed));
    }

    /** Shared state for the two directions of one SDL axis. */
    private static final class AxisDirectionState {
        private final int axis;
        private boolean negativePressed;
        private boolean positivePressed;

        AxisDirectionState(int axis) {
            this.axis = axis;
        }

        void setDirection(int direction, boolean pressed) {
            if (direction < 0) {
                negativePressed = pressed;
            } else {
                positivePressed = pressed;
            }
            int value = negativePressed == positivePressed ? 0
                : negativePressed ? TouchControlsScale.SDL_AXIS_MIN
                                  : TouchControlsScale.SDL_AXIS_MAX;
            setAxis(axis, value);
        }
    }

    /** C-pad direction: LUS maps right-stick axis signs to the four C buttons. */
    private static void addAxisDirectionButton(Context ctx, FrameLayout root,
                                               String label, AxisDirectionState state, int direction,
                                               int drawableRes, int diameterDp, int gravity,
                                               int marginEndDp, int marginVerticalDp) {
        View v = buildButton(ctx, root, label, drawableRes, diameterDp,
                             gravity, marginEndDp, marginVerticalDp);
        installPressListener(v, pressed -> state.setDirection(direction, pressed));
    }

    /** Menu-toggle button — single press → push F1 to SDL. No label. */
    private static void addMenuButton(Context ctx, FrameLayout root,
                                      int drawableRes, int diameterDp,
                                      int gravity,
                                      int marginEndDp, int marginVerticalDp) {
        View v = buildButton(ctx, root, /*label*/ null, drawableRes,
                             diameterDp, gravity, marginEndDp, marginVerticalDp);
        v.setOnTouchListener((view, ev) -> {
            if (sEditMode) return handlePositionEditTouch(view, ev);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN:
                    setPressedVisuals(view, true);
                    return true;
                case MotionEvent.ACTION_UP:
                    if (MenuInputPolicy.isPointInside(ev.getX(), ev.getY(),
                            view.getWidth(), view.getHeight())) {
                        toggleMenu();
                    }
                    setPressedVisuals(view, false);
                    return true;
                case MotionEvent.ACTION_POINTER_UP:
                case MotionEvent.ACTION_CANCEL:
                    setPressedVisuals(view, false);
                    return true;
                default:
                    return false;
            }
        });
    }

    /**
     * Build the visual: an ImageView with the N64-styled vector drawable
     * as background, optionally overlaid by a TextView with the label.
     * Returns the touch target (the outermost view).
     *
     * For sub-1-char labels we use a single ImageView (label-less / icon
     * baked into the vector). For multi-char labels we wrap ImageView +
     * TextView in a FrameLayout so the text floats centered above.
     */
    private static View buildButton(Context ctx, FrameLayout root,
                                    String label, int drawableRes, int diameterDp,
                                    int gravity,
                                    int marginEndDp, int marginVerticalDp) {
        Drawable bg = ctx.getResources().getDrawable(drawableRes, ctx.getTheme());

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(0, 0, gravity);
        applyButtonScale(ctx, lp, diameterDp, marginEndDp, marginVerticalDp, TouchControlsScale.DEFAULT_PERCENT);

        if (label == null) {
            // Icon baked into the drawable, no text overlay.
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(bg);
            iv.setLayoutParams(lp);
            root.addView(iv);
            registerPosition(iv, root, label == null ? "menu" : label);
            sScaleListeners.add(percent -> {
                applyButtonScaleForView(ctx, iv, lp, diameterDp, marginEndDp, marginVerticalDp, percent);
                iv.setLayoutParams(lp);
            });
            return iv;
        }

        // Stack the label on top of the drawable inside a FrameLayout
        // so the text floats centered without resizing the background.
        FrameLayout host = new FrameLayout(ctx);
        host.setLayoutParams(lp);

        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(bg);
        iv.setLayoutParams(new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT));
        host.addView(iv);

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        // Single chars get a bigger glyph; "Start" stays modest so it fits.
        float labelSp = label.length() <= 1 ? 32f : 16f;
        tv.setTextSize(labelSp);
        // Subtle shadow keeps the label readable over any background hue.
        tv.setShadowLayer(4f, 0f, 1.5f, Color.argb(0xC0, 0, 0, 0));
        tv.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams tvLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.CENTER);
        tv.setLayoutParams(tvLp);
        host.addView(tv);

        root.addView(host);
        registerPosition(host, root, label);
        sScaleListeners.add(percent -> {
            applyButtonScaleForView(ctx, host, lp, diameterDp, marginEndDp, marginVerticalDp, percent);
            host.setLayoutParams(lp);
            tv.setTextSize(labelSp * percent / 100f);
        });
        return host;
    }

    /** One compact four-way touch surface. D-pad sends SDL buttons; C-pad sends right-stick axes. */
    private static void addDirectionalPad(Context ctx, FrameLayout root, String key,
                                          boolean cPad, int gravity, int marginEndDp, int marginTopDp) {
        DirectionalPadView pad = new DirectionalPadView(ctx, cPad);
        int sizeDp = 116;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            TouchControlsScale.scaledPx(sizeDp, TouchControlsScale.DEFAULT_PERCENT,
                ctx.getResources().getDisplayMetrics().density),
            TouchControlsScale.scaledPx(sizeDp, TouchControlsScale.DEFAULT_PERCENT,
                ctx.getResources().getDisplayMetrics().density), gravity);
        if ((gravity & Gravity.END) != 0) lp.rightMargin = dp(ctx, marginEndDp);
        else lp.leftMargin = dp(ctx, marginEndDp);
        lp.topMargin = dp(ctx, marginTopDp);
        root.addView(pad, lp);
        registerPosition(pad, root, key);
        pad.setOnTouchListener((view, ev) -> sEditMode && handlePositionEditTouch(view, ev));
        sScaleListeners.add(percent -> {
            int size = TouchControlsScale.scaledPx(sizeDp, percent, ctx.getResources().getDisplayMetrics().density);
            lp.width = size; lp.height = size;
            if (!hasSavedPosition(pad)) {
                int margin = dp(ctx, marginEndDp) * percent / 100;
                if ((gravity & Gravity.END) != 0) { lp.rightMargin = margin; lp.leftMargin = 0; }
                else { lp.leftMargin = margin; lp.rightMargin = 0; }
                lp.topMargin = dp(ctx, marginTopDp) * percent / 100;
            } else {
                SharedPreferences prefs = ctx.getSharedPreferences("touch_layout", Context.MODE_PRIVATE);
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.leftMargin = Math.max(0, Math.round(prefs.getFloat(key + ".x", 0f) * Math.max(0, root.getWidth() - size)));
                lp.topMargin = Math.max(0, Math.round(prefs.getFloat(key + ".y", 0f) * Math.max(0, root.getHeight() - size)));
                lp.rightMargin = 0; lp.bottomMargin = 0;
            }
            pad.setScalePercent(percent);
            pad.setLayoutParams(lp);
        });
    }

    private static final class DirectionalPadView extends View {
        private final boolean cPad;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private int activeX, activeY;
        private int pointerId = -1;
        DirectionalPadView(Context ctx, boolean cPad) { super(ctx); this.cPad = cPad; setScalePercent(100); }
        void setScalePercent(int percent) { invalidate(); }
        @Override protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            float w=getWidth(), h=getHeight(), cx=w/2f, cy=h/2f, radius=Math.min(w,h)*0.47f;
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(cPad ? Color.argb(205,35,105,245) : Color.argb(205,35,170,80));
            canvas.drawCircle(cx,cy,radius,paint);
            paint.setStyle(android.graphics.Paint.Style.STROKE); paint.setStrokeWidth(Math.max(2f,dp(getContext(),2)));
            paint.setColor(Color.argb(220,255,255,255)); canvas.drawCircle(cx,cy,radius,paint);
            paint.setStyle(android.graphics.Paint.Style.FILL); paint.setTextAlign(android.graphics.Paint.Align.CENTER);
            paint.setTextSize(Math.max(14f, radius*0.42f));
            paint.setColor(Color.WHITE);
            canvas.drawText(cPad ? "C" : "✥",cx,cy+paint.getTextSize()*0.34f,paint);
            paint.setTextSize(Math.max(12f,radius*0.28f));
            canvas.drawText("▲",cx,cy-radius*0.40f+paint.getTextSize()*0.35f,paint);
            canvas.drawText("▼",cx,cy+radius*0.48f,paint);
            canvas.drawText("◀",cx-radius*0.47f,cy+paint.getTextSize()*0.35f,paint);
            canvas.drawText("▶",cx+radius*0.47f,cy+paint.getTextSize()*0.35f,paint);
        }
        @Override public boolean onTouchEvent(MotionEvent ev) {
            int idx=ev.getActionIndex();
            switch(ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: case MotionEvent.ACTION_POINTER_DOWN:
                    if(pointerId<0){pointerId=ev.getPointerId(idx); updateDirection(ev.getX(idx),ev.getY(idx));} return true;
                case MotionEvent.ACTION_MOVE:
                    if(pointerId>=0){int p=ev.findPointerIndex(pointerId);if(p>=0)updateDirection(ev.getX(p),ev.getY(p));} return true;
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_POINTER_UP:
                    if(pointerId==ev.getPointerId(idx)){pointerId=-1;setDirection(0,0);} return true;
                case MotionEvent.ACTION_CANCEL: pointerId=-1;setDirection(0,0);return true;
                default:return true;
            }
        }
        private void updateDirection(float x,float y){
            float dx=x-getWidth()/2f,dy=y-getHeight()/2f,dead=Math.min(getWidth(),getHeight())*0.16f;
            if(Math.hypot(dx,dy)<dead){setDirection(0,0);return;}
            float angle=(float)Math.atan2(dy,dx);
            int nx=Math.abs(dx)>Math.abs(dy)*0.65f?(dx<0?-1:1):0;
            int ny=Math.abs(dy)>Math.abs(dx)*0.65f?(dy<0?-1:1):0;
            if(nx==0&&ny==0){if(Math.abs(dx)>Math.abs(dy))nx=dx<0?-1:1;else ny=dy<0?-1:1;}
            setDirection(nx,ny);
        }
        private void setDirection(int x,int y){
            if(cPad){setAxis(TouchControlsScale.SDL_AXIS_RIGHT_X,x* (x<0?32768:32767));setAxis(TouchControlsScale.SDL_AXIS_RIGHT_Y,y* (y<0?32768:32767));}
            else {setButton(TouchControlsScale.SDL_BUTTON_DPAD_LEFT,x<0);setButton(TouchControlsScale.SDL_BUTTON_DPAD_RIGHT,x>0);
                setButton(TouchControlsScale.SDL_BUTTON_DPAD_UP,y<0);setButton(TouchControlsScale.SDL_BUTTON_DPAD_DOWN,y>0);}
        }
    }

    private static boolean hasSavedPosition(View view) {
        Object tag=view.getTag();
        if(!(tag instanceof PositionTag))return false;
        String key=((PositionTag)tag).key;
        return view.getContext().getSharedPreferences("touch_layout",Context.MODE_PRIVATE).contains(key+".x");
    }

    private static void applyButtonScaleForView(Context ctx, View view, FrameLayout.LayoutParams lp,
                                                int diameterDp, int marginEndDp, int marginVerticalDp, int percent) {
        boolean saved = hasSavedPosition(view);
        applyButtonScale(ctx, lp, diameterDp, marginEndDp, marginVerticalDp, percent);
        if (saved && view.getParent() instanceof FrameLayout) {
            // Recalculate from normalized preferences AFTER changing the size.
            // Keeping old pixel margins here races registerPosition() during Activity
            // recreation and can restore a stale/default left margin (often x=0).
            FrameLayout parent = (FrameLayout) view.getParent();
            SharedPreferences prefs = ctx.getSharedPreferences("touch_layout", Context.MODE_PRIVATE);
            String key = ((PositionTag) view.getTag()).key;
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = Math.max(0, Math.round(prefs.getFloat(key + ".x", 0f)
                * Math.max(0, parent.getWidth() - lp.width)));
            lp.topMargin = Math.max(0, Math.round(prefs.getFloat(key + ".y", 0f)
                * Math.max(0, parent.getHeight() - lp.height)));
            lp.rightMargin = 0;
            lp.bottomMargin = 0;
        }
    }

    /** Saved positions use normalized coordinates to survive screen-size changes. */
    private static final class PositionTag {
        final String key;
        int pointerId = -1;
        float downRawX, downRawY, startX, startY;
        PositionTag(String key) { this.key = key; }
    }

    private static void registerPosition(View view, FrameLayout parent, String key) {
        view.setTag(new PositionTag(key));
        view.post(() -> {
            SharedPreferences prefs = view.getContext().getSharedPreferences("touch_layout", Context.MODE_PRIVATE);
            if (!prefs.contains(key + ".x") || parent.getWidth() <= 0 || parent.getHeight() <= 0) return;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = Math.max(0, Math.round(prefs.getFloat(key + ".x", 0f) * Math.max(0, parent.getWidth() - view.getWidth())));
            lp.topMargin = Math.max(0, Math.round(prefs.getFloat(key + ".y", 0f) * Math.max(0, parent.getHeight() - view.getHeight())));
            view.setLayoutParams(lp);
        });
    }

    /** API-24-compatible screen coordinate for a pointer in a moving child view. */
    private static float rawCoordinate(View view, MotionEvent ev, int pointerIndex, boolean horizontal) {
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        return (horizontal ? ev.getX(pointerIndex) + location[0] : ev.getY(pointerIndex) + location[1]);
    }

    private static boolean handlePositionEditTouch(View view, MotionEvent ev) {
        Object value = view.getTag();
        if (!(value instanceof PositionTag)) return true;
        PositionTag state = (PositionTag) value;
        int index = ev.getActionIndex();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                if (state.pointerId < 0) {
                    state.pointerId = ev.getPointerId(index);
                    state.downRawX = rawCoordinate(view, ev, index, true); state.downRawY = rawCoordinate(view, ev, index, false);
                    state.startX = view.getX(); state.startY = view.getY();
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (state.pointerId < 0) return true;
                int pointerIndex = ev.findPointerIndex(state.pointerId);
                if (pointerIndex < 0) return true;
                FrameLayout parent = (FrameLayout) view.getParent();
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.leftMargin = Math.max(0, Math.min(Math.max(0, parent.getWidth() - view.getWidth()),
                    Math.round(state.startX + rawCoordinate(view, ev, pointerIndex, true) - state.downRawX)));
                lp.topMargin = Math.max(0, Math.min(Math.max(0, parent.getHeight() - view.getHeight()),
                    Math.round(state.startY + rawCoordinate(view, ev, pointerIndex, false) - state.downRawY)));
                view.setLayoutParams(lp);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if (state.pointerId == ev.getPointerId(index)) {
                    state.pointerId = -1;
                    FrameLayout parentView = (FrameLayout) view.getParent();
                    float nx = (float) view.getX() / Math.max(1, parentView.getWidth() - view.getWidth());
                    float ny = (float) view.getY() / Math.max(1, parentView.getHeight() - view.getHeight());
                    view.getContext().getSharedPreferences("touch_layout", Context.MODE_PRIVATE).edit()
                        .putFloat(state.key + ".x", Math.max(0f, Math.min(1f, nx)))
                        .putFloat(state.key + ".y", Math.max(0f, Math.min(1f, ny))).apply();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                state.pointerId = -1; return true;
            default: return true;
        }
    }

    private static void addEditButton(Context ctx, FrameLayout root) {
        TextView edit = new TextView(ctx);
        edit.setText("MOVER"); edit.setTextColor(Color.WHITE); edit.setTextSize(13f);
        edit.setGravity(Gravity.CENTER);
        edit.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8));
        edit.setBackgroundColor(Color.argb(210, 35, 85, 145));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP | Gravity.START);
        lp.leftMargin = dp(ctx, 112); lp.topMargin = dp(ctx, 24);
        root.addView(edit, lp);
        edit.setOnClickListener(v -> {
            sEditMode = !sEditMode;
            edit.setText(sEditMode ? "GUARDAR" : "MOVER");
            edit.setBackgroundColor(sEditMode ? Color.argb(230, 150, 90, 20) : Color.argb(210, 35, 85, 145));
            Toast.makeText(ctx, sEditMode ? "Arrastra los botones y pulsa GUARDAR al terminar."
                : "Distribución de controles guardada.", Toast.LENGTH_SHORT).show();
        });
    }

    /**
     * Sets the size and margins of a button. Both scale, so the buttons keep their arrangement around their corner.
     *
     * @param lp layout parameters to change; their gravity says which margins apply
     * @param percent size of the controls in percent
     */
    private static void applyButtonScale(Context ctx, FrameLayout.LayoutParams lp, int diameterDp,
                                         int marginEndDp, int marginVerticalDp, int percent) {
        float density = ctx.getResources().getDisplayMetrics().density;
        int marginEndPx  = TouchControlsScale.scaledPx(marginEndDp, percent, density);
        int marginVertPx = TouchControlsScale.scaledPx(marginVerticalDp, percent, density);
        lp.width  = TouchControlsScale.scaledPx(diameterDp, percent, density);
        lp.height = lp.width;
        if ((lp.gravity & Gravity.BOTTOM) != 0) lp.bottomMargin = marginVertPx;
        if ((lp.gravity & Gravity.TOP)    != 0) lp.topMargin    = marginVertPx;
        if ((lp.gravity & Gravity.END)    != 0) lp.rightMargin  = marginEndPx;
        if ((lp.gravity & Gravity.START)  != 0) lp.leftMargin   = marginEndPx;
    }

    /** Visual feedback on touch: 92% scale + 70% alpha while held. */
    private static void setPressedVisuals(View v, boolean pressed) {
        if (pressed) {
            v.animate().scaleX(0.92f).scaleY(0.92f).alpha(0.7f)
                       .setDuration(40).start();
        } else {
            v.animate().scaleX(1.0f).scaleY(1.0f).alpha(1.0f)
                       .setDuration(80).start();
        }
    }

    private static int dp(Context ctx, int dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }
}
