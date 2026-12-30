package com.jrickey.battleship;

/**
 * Default place and size of one on-screen control, in dp at 100%.
 */
enum TouchControlSpec {
    A("A", false, Horizontal.END, 24, Vertical.BOTTOM, 60, 120),
    B("B", false, Horizontal.END, TouchControlsScale.B_MARGIN_END_DP,
      Vertical.BOTTOM, TouchControlsScale.B_MARGIN_BOTTOM_DP, TouchControlsScale.B_DIAMETER_DP),
    /** Bottom centre, well away from A to avoid mistaps. */
    START("Start", false, Horizontal.CENTER, 0, Vertical.BOTTOM, 24, TouchControlsScale.START_DIAMETER_DP),
    Z("Z", false, Horizontal.END, 130,
      Vertical.TOP, TouchControlsScale.SHOULDER_MARGIN_TOP_DP, TouchControlsScale.SHOULDER_DIAMETER_DP),
    R("R", false, Horizontal.END, 24,
      Vertical.TOP, TouchControlsScale.SHOULDER_MARGIN_TOP_DP, TouchControlsScale.SHOULDER_DIAMETER_DP),
    MENU("menu", false, Horizontal.START, 24, Vertical.TOP, 24, 70),
    L("L", true, Horizontal.END, 236,
      Vertical.TOP, TouchControlsScale.SHOULDER_MARGIN_TOP_DP, TouchControlsScale.SHOULDER_DIAMETER_DP),
    D_PAD("dpad", true, Horizontal.START, 166, Vertical.TOP, 24, TouchControlsScale.PAD_DIAMETER_DP),
    C_PAD("cpad", true, Horizontal.END, 272, Vertical.BOTTOM, 96, TouchControlsScale.PAD_DIAMETER_DP);

    enum Horizontal { START, CENTER, END }

    enum Vertical { TOP, BOTTOM }

    /** Name of the control in the saved layout. */
    final String key;
    /** True for the controls that only the layout with extra buttons shows. */
    final boolean extra;
    private final Horizontal horizontal;
    private final int marginHorizontalDp;
    private final Vertical vertical;
    private final int marginVerticalDp;
    private final int diameterDp;

    TouchControlSpec(String key, boolean extra, Horizontal horizontal, int marginHorizontalDp,
                     Vertical vertical, int marginVerticalDp, int diameterDp) {
        this.key = key;
        this.extra = extra;
        this.horizontal = horizontal;
        this.marginHorizontalDp = marginHorizontalDp;
        this.vertical = vertical;
        this.marginVerticalDp = marginVerticalDp;
        this.diameterDp = diameterDp;
    }

    /**
     * @param percent size of the controls in percent
     * @param density display density
     * @return diameter in pixels
     */
    int diameterPx(int percent, float density) {
        return TouchControlsScale.scaledPx(diameterDp, percent, density);
    }

    /**
     * Default left edge. The margin scales with the size, so the buttons keep their arrangement around their corner.
     *
     * @param overlayWidthPx width of the overlay in pixels
     * @return distance in pixels from the left of the overlay
     */
    int defaultLeftPx(int overlayWidthPx, int percent, float density) {
        int margin = TouchControlsScale.scaledPx(marginHorizontalDp, percent, density);
        int free = overlayWidthPx - diameterPx(percent, density);
        switch (horizontal) {
            case START:
                return margin;
            case CENTER:
                return free / 2 + margin;
            default:
                return free - margin;
        }
    }

    /**
     * Default top edge, see {@link #defaultLeftPx}.
     *
     * @param overlayHeightPx height of the overlay in pixels
     * @return distance in pixels from the top of the overlay
     */
    int defaultTopPx(int overlayHeightPx, int percent, float density) {
        int margin = TouchControlsScale.scaledPx(marginVerticalDp, percent, density);
        if (vertical == Vertical.TOP) {
            return margin;
        }
        return overlayHeightPx - diameterPx(percent, density) - margin;
    }
}
