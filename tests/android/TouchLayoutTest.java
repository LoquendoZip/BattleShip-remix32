package com.jrickey.battleship;

import java.util.Map;

public final class TouchLayoutTest {
    /** Smallest overlay that the standard buttons fit in at 100%, about a 16:9 phone without its system bars. */
    private static final int SMALL_WIDTH_PX = 602;
    private static final int SMALL_HEIGHT_PX = 314;
    private static final float DENSITY = 1f;
    private static final float STICK_RING_DP = 70f;
    private static int sTestsRun = 0;

    private TouchLayoutTest() {
    }

    private static void assertEquals(Object expected, Object actual, String context) {
        if (!expected.equals(actual)) {
            throw new AssertionError(context + ": expected " + expected + " but got " + actual);
        }
    }

    private static void assertTrue(boolean condition, String context) {
        if (!condition) {
            throw new AssertionError(context);
        }
    }

    /** Circle of a control: centre X, centre Y and radius. */
    private static float[] circleOf(TouchControlSpec spec, int width, int height, int percent) {
        float radius = spec.diameterPx(percent, DENSITY) / 2f;
        return new float[] {spec.defaultLeftPx(width, percent, DENSITY) + radius,
                            spec.defaultTopPx(height, percent, DENSITY) + radius, radius};
    }

    private static float[] stickCircle(int width, int height, int percent) {
        return new float[] {TouchControlsScale.stickCenterMarginPx(width / 2, percent, DENSITY),
                            height - TouchControlsScale.stickCenterMarginPx(height, percent, DENSITY),
                            TouchControlsScale.scaledPx(STICK_RING_DP, percent, DENSITY)};
    }

    private static void assertApart(float[] a, float[] b, String context) {
        // Rounding of the scaled sizes may bring two edges one pixel closer.
        assertTrue(Math.hypot(a[0] - b[0], a[1] - b[1]) >= a[2] + b[2] - 1f, context);
    }

    private static void assertNoOverlap(int width, int height, int requestedPercent) {
        int percent = TouchControlsScale.effectivePercent(requestedPercent, width, height);
        TouchControlSpec[] specs = TouchControlSpec.values();
        for (int i = 0; i < specs.length; i++) {
            String context = specs[i] + " at " + percent + "% on " + width + "x" + height;
            float[] circle = circleOf(specs[i], width, height, percent);
            assertApart(circle, stickCircle(width, height, percent), context + " and stick");
            for (int j = i + 1; j < specs.length; j++) {
                assertApart(circle, circleOf(specs[j], width, height, percent), context + " and " + specs[j]);
            }
        }
    }

    private static void shouldNotOverlapControls_inDefaultPlaces() {
        // Given
        int[][] overlays = {{SMALL_WIDTH_PX, SMALL_HEIGHT_PX}, {752, 314}, {800, 360}, {873, 363}, {1280, 800}};
        int[] sizes = {50, 75, 100, 125, 150};

        for (int[] overlay : overlays) {
            for (int size : sizes) {
                // When / Then
                assertNoOverlap(overlay[0], overlay[1], size);
            }
        }
    }

    private static void shouldKeepOriginalPlaces_ofStandardButtons() {
        // When
        int aLeft = TouchControlSpec.A.defaultLeftPx(800, 100, DENSITY);
        int aTop = TouchControlSpec.A.defaultTopPx(360, 100, DENSITY);
        int startLeft = TouchControlSpec.START.defaultLeftPx(800, 100, DENSITY);
        int menuLeft = TouchControlSpec.MENU.defaultLeftPx(800, 50, DENSITY);

        // Then
        assertEquals(656, aLeft, "A: 24 dp from the right");
        assertEquals(180, aTop, "A: 60 dp from the bottom");
        assertEquals(365, startLeft, "Start: centred");
        assertEquals(12, menuLeft, "menu at 50%");
    }

    private static void shouldStartWithoutExtraButtons() {
        // When
        TouchLayout layout = new TouchLayout();

        // Then
        assertEquals(false, layout.hasExtraButtons(), "extra buttons");
        assertTrue(layout.positionOf("A") == null, "A is in its default place");
    }

    private static void shouldRestoreStandardLayout_whenExtraButtonsAreTurnedOff() {
        // Given
        TouchLayout layout = new TouchLayout();
        layout.move("A", new TouchPosition(0.25f, 0.5f));
        layout.setExtraButtons(true);
        boolean extraStartsAtDefault = layout.positionOf("A") == null;
        layout.move("A", new TouchPosition(1f, 1f));

        // When
        layout.setExtraButtons(false);

        // Then
        assertTrue(extraStartsAtDefault, "the other layout has its own places");
        assertEquals(0.25f, layout.positionOf("A").x, "A in the standard layout");
    }

    private static void shouldResetOnlyCurrentLayout() {
        // Given
        TouchLayout layout = new TouchLayout();
        layout.move("A", new TouchPosition(0.25f, 0.5f));
        layout.setExtraButtons(true);
        layout.move("L", new TouchPosition(0.1f, 0.1f));

        // When
        layout.resetPositions();

        // Then
        assertTrue(layout.positionOf("L") == null, "L went back");
        layout.setExtraButtons(false);
        assertEquals(0.25f, layout.positionOf("A").x, "A in the standard layout");
    }

    private static void shouldNotChangeSavedLayout_whenDraftIsEdited() {
        // Given
        TouchLayout saved = new TouchLayout();
        saved.move("A", new TouchPosition(0.25f, 0.5f));

        // When
        TouchLayout draft = saved.copy();
        draft.move("A", new TouchPosition(1f, 1f));
        draft.setExtraButtons(true);

        // Then
        assertEquals(0.25f, saved.positionOf("A").x, "saved A");
        assertEquals(false, saved.hasExtraButtons(), "saved extra buttons");
    }

    private static void shouldRestoreSavedPositions() {
        // Given
        TouchLayout layout = new TouchLayout();
        layout.move("A", new TouchPosition(0.25f, 0.5f));
        layout.setExtraButtons(true);
        layout.move("cpad", new TouchPosition(0.75f, 0.1f));

        // When
        TouchLayout loaded = new TouchLayout();
        for (Map.Entry<String, TouchPosition> entry : layout.savedPositions().entrySet()) {
            loaded.restorePosition(entry.getKey(), entry.getValue());
        }

        // Then
        assertEquals(0.25f, loaded.positionOf("A").x, "standard A");
        loaded.setExtraButtons(true);
        assertEquals(0.75f, loaded.positionOf("cpad").x, "extra C-pad");
    }

    private static void shouldStayInsideOverlay_whenDraggedOutOrResized() {
        // When
        TouchPosition topLeft = TouchPosition.fromPixels(-50f, -1f, 700, 200);
        TouchPosition bottomRight = TouchPosition.fromPixels(900f, 900f, 700, 200);
        TouchPosition invalid = new TouchPosition(Float.NaN, 0.5f);

        // Then
        assertEquals(0, topLeft.leftPx(700), "left edge");
        assertEquals(0, topLeft.topPx(200), "top edge");
        assertEquals(700, bottomRight.leftPx(700), "right edge");
        assertEquals(100, bottomRight.topPx(100), "bottom edge of a smaller overlay");
        assertEquals(0, bottomRight.leftPx(-10), "control larger than the overlay");
        assertEquals(0, invalid.leftPx(700), "not a number");
    }

    private static void shouldReadEightDirections() {
        // Given
        float size = 100f;
        float[][] touches = {{40, 0}, {-40, 0}, {0, 40}, {0, -40}, {30, 30}, {-30, 30}, {30, -30}, {-30, -30}, {40, 10}};
        int[][] expected = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, 1}, {1, -1}, {-1, -1}, {1, 0}};

        for (int i = 0; i < touches.length; i++) {
            // When
            int x = PadDirection.horizontal(touches[i][0], touches[i][1], size);
            int y = PadDirection.vertical(touches[i][0], touches[i][1], size);

            // Then
            assertEquals(expected[i][0], x, "horizontal of touch " + i);
            assertEquals(expected[i][1], y, "vertical of touch " + i);
        }
    }

    private static void shouldPressNothing_inDeadZone() {
        // When
        int x = PadDirection.horizontal(10f, 10f, 100f);
        int y = PadDirection.vertical(10f, 10f, 100f);

        // Then
        assertEquals(0, x, "horizontal");
        assertEquals(0, y, "vertical");
    }

    private static void run(String name, Runnable test) {
        test.run();
        sTestsRun++;
        System.out.println("PASS: " + name);
    }

    public static void main(String[] args) {
        run("shouldNotOverlapControls_inDefaultPlaces", TouchLayoutTest::shouldNotOverlapControls_inDefaultPlaces);
        run("shouldKeepOriginalPlaces_ofStandardButtons", TouchLayoutTest::shouldKeepOriginalPlaces_ofStandardButtons);
        run("shouldStartWithoutExtraButtons", TouchLayoutTest::shouldStartWithoutExtraButtons);
        run("shouldRestoreStandardLayout_whenExtraButtonsAreTurnedOff",
                TouchLayoutTest::shouldRestoreStandardLayout_whenExtraButtonsAreTurnedOff);
        run("shouldResetOnlyCurrentLayout", TouchLayoutTest::shouldResetOnlyCurrentLayout);
        run("shouldNotChangeSavedLayout_whenDraftIsEdited", TouchLayoutTest::shouldNotChangeSavedLayout_whenDraftIsEdited);
        run("shouldRestoreSavedPositions", TouchLayoutTest::shouldRestoreSavedPositions);
        run("shouldStayInsideOverlay_whenDraggedOutOrResized",
                TouchLayoutTest::shouldStayInsideOverlay_whenDraggedOutOrResized);
        run("shouldReadEightDirections", TouchLayoutTest::shouldReadEightDirections);
        run("shouldPressNothing_inDeadZone", TouchLayoutTest::shouldPressNothing_inDeadZone);
        System.out.println("All " + sTestsRun + " tests passed.");
    }
}
