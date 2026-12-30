package com.jrickey.battleship;

import android.app.Activity;
import android.content.Context;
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
 *   - Bottom-left corner: fixed-anchor virtual analog stick ({@link AnalogStickView}),
 *     which takes touches from the whole left half.
 *   - Right half: face-button cluster.
 *   - Top corners: shoulder/trigger buttons (Z, R) and the menu hamburger.
 *
 *        [≡]                                          [Z]    [R]
 *
 *
 *                                                        [B]    [A]
 *                                                            [Start]
 *
 * This is the default layout. The layout editor ({@link TouchLayoutEditor}, opened
 * from the port menu) moves the controls and can add L, a D-pad and a C-pad.
 * {@link TouchControlSpec} has the default places.
 *
 * Mappings (match libultraship's N64-to-SDL defaults in
 * ControllerDefaultMappings.cpp):
 *
 *     A     = SDL_CONTROLLER_BUTTON_A
 *     B     = SDL_CONTROLLER_BUTTON_B
 *     Start = SDL_CONTROLLER_BUTTON_START
 *     Z     = SDL_CONTROLLER_AXIS_TRIGGERLEFT  (full positive, axis-mapped — Z is a digital button on real N64, but LUS maps it from a controller trigger axis)
 *     R     = SDL_CONTROLLER_AXIS_TRIGGERRIGHT (full positive — same story)
 *     L     = SDL_CONTROLLER_BUTTON_LEFTSHOULDER
 *     D-pad = SDL_CONTROLLER_BUTTON_DPAD_*
 *     C-pad = SDL_CONTROLLER_AXIS_RIGHTX/RIGHTY
 *     Menu  = SDL_KEYDOWN F1 (matches Gui.cpp's TOGGLE_BTN)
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
    /** Did the player ask for the layout editor in the port menu? Reading it clears the request. */
    public static native boolean takeLayoutEditRequest();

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
    public static final int SDL_CONTROLLER_BUTTON_LEFTSHOULDER  = 9;
    public static final int SDL_CONTROLLER_BUTTON_DPAD_UP       = 11;
    public static final int SDL_CONTROLLER_BUTTON_DPAD_DOWN     = 12;
    public static final int SDL_CONTROLLER_BUTTON_DPAD_LEFT     = 13;
    public static final int SDL_CONTROLLER_BUTTON_DPAD_RIGHT    = 14;

    /** SDL_GameControllerAxis mirrors. Triggers go 0..32767. */
    public static final int SDL_CONTROLLER_AXIS_RIGHTX          = 2;
    public static final int SDL_CONTROLLER_AXIS_RIGHTY          = 3;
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

    /** Every control of the installed overlay, and the size they have now. */
    private static final List<MovableControl> sControls = new ArrayList<>();
    private static TouchLayoutEditor sEditor;
    /** Physical controllers paired now. Counted when an input device changes, not on every poll. */
    private static int sGamepadCount;
    private static int sAppliedScalePercent = TouchControlsScale.DEFAULT_PERCENT;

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
        sControls.clear();
        sEditor = null;
    }

    /**
     * Build the overlay and addContentView() it onto the Activity. Must
     * be called AFTER super.onCreate so SDLActivity has already installed
     * its surface as the root content view.
     */
    public static void install(Activity activity) {
        FrameLayout root = new FrameLayout(activity);
        sControls.clear();
        sGamepadCount = countGamepads();
        sAppliedScalePercent = TouchControlsScale.DEFAULT_PERCENT;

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

        // Left half of gameplayLayer: analog stick capture region.
        AnalogStickView stick = new AnalogStickView(activity);
        sControls.add(stick);
        stick.setOnTouchListener((view, ev) -> isEditingLayout() && sEditor.onControlTouch(stick, ev));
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
                boolean resized = right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop;
                if (resized) {
                    // Posted because a layout request made during a layout pass can be dropped.
                    gameplayLayer.post(TouchOverlay::placeControls);
                }
                updateSystemGestureExclusion(gameplayLayer);
            });

        addBtnButton(gameplayLayer, TouchControlSpec.A, R.drawable.btn_n64_a, SDL_CONTROLLER_BUTTON_A);
        addBtnButton(gameplayLayer, TouchControlSpec.B, R.drawable.btn_n64_b, SDL_CONTROLLER_BUTTON_B);
        addBtnButton(gameplayLayer, TouchControlSpec.START, R.drawable.btn_n64_start, SDL_CONTROLLER_BUTTON_START);
        // Z and R map to trigger axes; see setTrigger() helper for the
        // raw-value convention.
        addAxisButton(gameplayLayer, TouchControlSpec.Z, R.drawable.btn_n64_z, SDL_CONTROLLER_AXIS_TRIGGERLEFT);
        addAxisButton(gameplayLayer, TouchControlSpec.R, R.drawable.btn_n64_r, SDL_CONTROLLER_AXIS_TRIGGERRIGHT);
        addBtnButton(gameplayLayer, TouchControlSpec.L, R.drawable.btn_n64_r, SDL_CONTROLLER_BUTTON_LEFTSHOULDER);
        addPad(gameplayLayer, TouchControlSpec.D_PAD, Color.argb(0xCD, 0x5A, 0x5A, 0x5A), "",
               TouchOverlay::setDPadDirection);
        addPad(gameplayLayer, TouchControlSpec.C_PAD, Color.argb(0xCD, 0xE6, 0xB4, 0x1E), "C",
               TouchOverlay::setCPadDirection);

        // The menu button lives in its own layer.
        addMenuButton(menuLayer, TouchControlSpec.MENU, R.drawable.btn_n64_menu);

        root.addView(gameplayLayer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(menuLayer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT));

        sEditor = new TouchLayoutEditor(activity, root, new TouchLayoutStore(activity), new TouchLayoutEditor.Host() {
            @Override public void showLayout(TouchLayout layout) { placeControls(); }
            @Override public void releaseControls()              { TouchOverlay.releaseControls(); }
            @Override public int scalePercent()                  { return sAppliedScalePercent; }
        });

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
        placeControls();
        Log.i(TAG, "touch controls size: " + percent + "%");
    }

    /** Puts every control where the current layout and size want it. */
    private static void placeControls() {
        if (sEditor == null) {
            return;
        }
        for (MovableControl control : sControls) {
            control.place(sEditor.currentLayout(), sAppliedScalePercent);
        }
    }

    private static void releaseControls() {
        for (MovableControl control : sControls) {
            control.release();
        }
    }

    static boolean isEditingLayout() {
        return sEditor != null && sEditor.isEditing();
    }

    /**
     * Leaves the layout editor without saving.
     *
     * @return whether the editor was open
     */
    static boolean cancelLayoutEdit() {
        if (!isEditingLayout()) {
            return false;
        }
        sEditor.cancel();
        return true;
    }

    /** Opens the layout editor when the port menu asked for it, and closes it when the controls get hidden. */
    private static void refreshLayoutEditor(View gameplayLayer) {
        if (isEditingLayout()) {
            if (gameplayLayer.getVisibility() != View.VISIBLE) {
                sEditor.cancel();
            }
            return;
        }
        if (isMenuVisibleSafe() || !takeLayoutEditRequestSafe()) {
            return;
        }
        if (!areVirtualControlsActive()) {
            Toast.makeText(gameplayLayer.getContext(), "Disconnect the controller to edit the touch controls.",
                           Toast.LENGTH_LONG).show();
            return;
        }
        sEditor.begin();
    }

    private static boolean takeLayoutEditRequestSafe() {
        try {
            return takeLayoutEditRequest();
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    static boolean areVirtualControlsActive() {
        return sGamepadCount == 0;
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
        int edgeTop = Math.max(0, h - maxEdgeHeightPx);
        Rect leftEdge = new Rect(0, edgeTop, Math.min(w, edgeWidthPx), h);
        Rect rightEdge = new Rect(Math.max(0, w - edgeWidthPx), edgeTop, w, h);
        gameplayLayer.setSystemGestureExclusionRects(Arrays.asList(leftEdge, rightEdge));
    }

    private static void refreshOverlayVisibility(View gameplayLayer, View menuLayer) {
        boolean menuOpen = isMenuVisibleSafe();
        int vis = (menuOpen || !areVirtualControlsActive()) ? View.GONE : View.VISIBLE;
        boolean changed = gameplayLayer.getVisibility() != vis;
        gameplayLayer.setVisibility(vis);
        menuLayer.setVisibility(vis);
        if (changed) {
            if (vis != View.VISIBLE) {
                releaseControls();
            }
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
                refreshLayoutEditor(gameplayLayer);
                ui.postDelayed(this, 100);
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
            sGamepadCount = count;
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

    // ── Control factories ───────────────────────────────────────────────

    /** Receives the press and the release of a button. */
    private interface PressListener {
        void onPressed(boolean pressed);
    }

    /** Follows the finger that pressed a button, so another finger cannot release it. */
    private static final class PressTracker {
        private static final int NO_POINTER = -1;
        private final View view;
        private final PressListener listener;
        private int activePointerId = NO_POINTER;

        PressTracker(View view, PressListener listener) {
            this.view = view;
            this.listener = listener;
        }

        boolean onTouch(MotionEvent ev) {
            int pointerId = ev.getPointerId(ev.getActionIndex());
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN:
                    if (activePointerId == NO_POINTER) {
                        activePointerId = pointerId;
                        listener.onPressed(true);
                        setPressedVisuals(view, true);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_POINTER_UP:
                    if (pointerId == activePointerId) {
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

        void release() {
            if (activePointerId == NO_POINTER) {
                return;
            }
            activePointerId = NO_POINTER;
            listener.onPressed(false);
            setPressedVisuals(view, false);
        }
    }

    /** Plain SDL button — DOWN sets, UP clears. */
    private static void addBtnButton(FrameLayout layer, TouchControlSpec spec, int drawableRes, int sdlButton) {
        addPressButton(layer, spec, drawableRes, pressed -> setButton(sdlButton, pressed));
    }

    /** Trigger-axis button. Press/release routes through {@link #setTrigger}
     *  so the half-range vs full-range axis convention lives in one place. */
    private static void addAxisButton(FrameLayout layer, TouchControlSpec spec, int drawableRes, int sdlAxis) {
        addPressButton(layer, spec, drawableRes, pressed -> setTrigger(sdlAxis, pressed));
    }

    private static void addPressButton(FrameLayout layer, TouchControlSpec spec, int drawableRes,
                                       PressListener listener) {
        TouchControl control = buildButton(layer, spec, spec.key, drawableRes);
        PressTracker tracker = new PressTracker(control.view(), listener);
        control.setReleaseAction(tracker::release);
        control.view().setOnTouchListener((view, ev) ->
            isEditingLayout() ? sEditor.onControlTouch(control, ev) : tracker.onTouch(ev));
    }

    private static void addPad(FrameLayout layer, TouchControlSpec spec, int color, String label,
                               DirectionalPadView.DirectionListener listener) {
        DirectionalPadView pad = new DirectionalPadView(layer.getContext(), color, label, listener);
        TouchControl control = addControl(layer, new TouchControl(spec, pad, null, 0f));
        control.setReleaseAction(pad::release);
        pad.setOnTouchListener((view, ev) -> isEditingLayout() && sEditor.onControlTouch(control, ev));
    }

    private static void setDPadDirection(int x, int y) {
        setButton(SDL_CONTROLLER_BUTTON_DPAD_LEFT,  x < 0);
        setButton(SDL_CONTROLLER_BUTTON_DPAD_RIGHT, x > 0);
        setButton(SDL_CONTROLLER_BUTTON_DPAD_UP,    y < 0);
        setButton(SDL_CONTROLLER_BUTTON_DPAD_DOWN,  y > 0);
    }

    /** LUS maps each direction of the right stick to a C button. */
    private static void setCPadDirection(int x, int y) {
        setAxis(SDL_CONTROLLER_AXIS_RIGHTX, x * 32767);
        setAxis(SDL_CONTROLLER_AXIS_RIGHTY, y * 32767);
    }

    /** Menu-toggle button — single press → push F1 to SDL. No label. */
    private static void addMenuButton(FrameLayout layer, TouchControlSpec spec, int drawableRes) {
        TouchControl control = buildButton(layer, spec, /*label*/ null, drawableRes);
        // A press that the editor or the menu took over must not open the menu when the finger is lifted.
        boolean[] pressStarted = {false};
        control.setReleaseAction(() -> {
            pressStarted[0] = false;
            setPressedVisuals(control.view(), false);
        });
        control.view().setOnTouchListener((view, ev) -> {
            if (isEditingLayout()) {
                return sEditor.onControlTouch(control, ev);
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN:
                    pressStarted[0] = true;
                    setPressedVisuals(view, true);
                    return true;
                case MotionEvent.ACTION_UP:
                    if (pressStarted[0] && MenuInputPolicy.isPointInside(ev.getX(), ev.getY(),
                            view.getWidth(), view.getHeight())) {
                        toggleMenu();
                    }
                    pressStarted[0] = false;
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
     * {@link TouchControl#place} gives it its size and place.
     *
     * Without a label (icon baked into the vector) the touch target is the
     * ImageView. With one we wrap ImageView + TextView in a FrameLayout so
     * the text floats centered above.
     */
    private static TouchControl buildButton(FrameLayout layer, TouchControlSpec spec, String label, int drawableRes) {
        Context ctx = layer.getContext();
        Drawable bg = ctx.getResources().getDrawable(drawableRes, ctx.getTheme());
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(bg);

        if (label == null) {
            return addControl(layer, new TouchControl(spec, iv, null, 0f));
        }

        FrameLayout host = new FrameLayout(ctx);
        host.addView(iv, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT));

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        // Single chars get a bigger glyph; "Start" stays modest so it fits.
        float labelSp = label.length() <= 1 ? 32f : 16f;
        // Subtle shadow keeps the label readable over any background hue.
        tv.setShadowLayer(4f, 0f, 1.5f, Color.argb(0xC0, 0, 0, 0));
        tv.setGravity(Gravity.CENTER);
        host.addView(tv, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.CENTER));
        return addControl(layer, new TouchControl(spec, host, tv, labelSp));
    }

    private static TouchControl addControl(FrameLayout layer, TouchControl control) {
        layer.addView(control.view(), new FrameLayout.LayoutParams(0, 0));
        sControls.add(control);
        return control;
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
