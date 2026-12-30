#pragma once
namespace ssb64 {
void RegisterFocusListener();

/**
 * Tells whether the game is silent because its window lost the focus ("Mute on Focus Loss").
 * The saved volume never changes: a save made while the window is unfocused would keep a zero.
 * @return true while the window is unfocused and the option is on.
 */
bool IsMutedByFocusLoss();
}
