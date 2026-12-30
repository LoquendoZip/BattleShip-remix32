package com.jrickey.battleship;

import java.util.HashMap;
import java.util.Map;

/**
 * What the player chose in the touch layout editor: whether L, the D-pad and the C-pad are shown, and where each moved
 * control goes. The layouts with and without the extra buttons keep separate positions, so turning the extra buttons off
 * brings the previous layout back.
 */
final class TouchLayout {
    private static final String STANDARD_PREFIX = "standard.";
    private static final String EXTRA_PREFIX = "extra.";

    private boolean extraButtons;
    /** Moved controls of both layouts, by prefixed key. A control that was not moved has no entry. */
    private final Map<String, TouchPosition> positions = new HashMap<>();

    TouchLayout copy() {
        TouchLayout copy = new TouchLayout();
        copy.extraButtons = extraButtons;
        copy.positions.putAll(positions);
        return copy;
    }

    boolean hasExtraButtons() {
        return extraButtons;
    }

    void setExtraButtons(boolean enabled) {
        extraButtons = enabled;
    }

    /**
     * @param controlKey name of the control
     * @return its position in the current layout, or null when it is in its default place
     */
    TouchPosition positionOf(String controlKey) {
        return positions.get(prefix() + controlKey);
    }

    void move(String controlKey, TouchPosition position) {
        positions.put(prefix() + controlKey, position);
    }

    /** Puts every control of the current layout back in its default place. The other layout does not change. */
    void resetPositions() {
        String prefix = prefix();
        positions.keySet().removeIf(key -> key.startsWith(prefix));
    }

    /** @return moved controls of both layouts, to save them */
    Map<String, TouchPosition> savedPositions() {
        return new HashMap<>(positions);
    }

    /**
     * @param savedKey key from {@link #savedPositions}
     */
    void restorePosition(String savedKey, TouchPosition position) {
        positions.put(savedKey, position);
    }

    private String prefix() {
        return extraButtons ? EXTRA_PREFIX : STANDARD_PREFIX;
    }
}
