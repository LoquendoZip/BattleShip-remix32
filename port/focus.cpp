#include "focus.h"

#include <atomic>

#include "libultraship/bridge/consolevariablebridge.h"
#include "hooks/Events.h"

namespace ssb64 {

static std::atomic<bool> sIsWindowFocused = true;

static void OnWindowFocus(IEvent* raw) {
    sIsWindowFocused = reinterpret_cast<WindowFocusEvent*>(raw)->Focused;
}

void RegisterFocusListener() {
    REGISTER_LISTENER(WindowFocusEvent, EVENT_PRIORITY_NORMAL, OnWindowFocus);
}

bool IsMutedByFocusLoss() {
    return !sIsWindowFocused && CVarGetInteger("gSettings.FocusControl.MuteOnFocusLoss", 0) != 0;
}

} // namespace ssb64
