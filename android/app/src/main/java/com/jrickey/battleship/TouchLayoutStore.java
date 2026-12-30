package com.jrickey.battleship;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Map;

/**
 * Saves the touch layout in the app's private preferences.
 */
final class TouchLayoutStore {
    private static final String PREFERENCES = "touch_layout";
    private static final String EXTRA_BUTTONS = "extra_buttons";
    private static final String X_SUFFIX = ".x";
    private static final String Y_SUFFIX = ".y";

    private final SharedPreferences preferences;

    TouchLayoutStore(Context ctx) {
        preferences = ctx.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    TouchLayout load() {
        TouchLayout layout = new TouchLayout();
        layout.setExtraButtons(preferences.getBoolean(EXTRA_BUTTONS, false));
        for (String entry : preferences.getAll().keySet()) {
            if (!entry.endsWith(X_SUFFIX)) {
                continue;
            }
            String key = entry.substring(0, entry.length() - X_SUFFIX.length());
            layout.restorePosition(key, new TouchPosition(
                preferences.getFloat(entry, 0f), preferences.getFloat(key + Y_SUFFIX, 0f)));
        }
        return layout;
    }

    void save(TouchLayout layout) {
        SharedPreferences.Editor editor = preferences.edit().clear();
        editor.putBoolean(EXTRA_BUTTONS, layout.hasExtraButtons());
        for (Map.Entry<String, TouchPosition> moved : layout.savedPositions().entrySet()) {
            editor.putFloat(moved.getKey() + X_SUFFIX, moved.getValue().x);
            editor.putFloat(moved.getKey() + Y_SUFFIX, moved.getValue().y);
        }
        editor.apply();
    }
}
