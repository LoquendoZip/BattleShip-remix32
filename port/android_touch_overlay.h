#pragma once

/** Size of the Android touch controls in percent, limited by TouchControlsScale.java to the same range. */
#define PORT_TOUCH_CONTROLS_SCALE_CVAR "gSettings.TouchControlsScale"
#define PORT_TOUCH_CONTROLS_SCALE_DEFAULT 100
#define PORT_TOUCH_CONTROLS_SCALE_MIN 50
#define PORT_TOUCH_CONTROLS_SCALE_MAX 150

#ifdef __cplusplus
extern "C" {
#endif

/** Copies the chosen size for the Android UI thread. Call on the game thread, once per frame. */
void port_touch_overlay_sync_scale(void);

/** Closes the port menu and opens the touch layout editor of TouchOverlay.java. Call on the game thread, from the menu. */
void port_touch_overlay_request_layout_edit(void);

#ifdef __cplusplus
}
#endif
