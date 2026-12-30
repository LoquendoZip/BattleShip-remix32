# Port menu options: lost volume, short slider and options without effect

**Date:** 2026-12-30
**Status:** fixed, port-only options

Found while matching the port menu with the launcher settings ("Launcher settings" in
[build_and_roms](../remix/build_and_roms.md)). The original game and Smash Remix have none of these options.

## Mute on Focus Loss could leave the game silent

`port/focus.cpp` muted by writing 0 to `gSettings.Audio.MasterVolume` and wrote the old value back on focus. Any save in between,
followed by a close or a crash, kept the 0. The listener now only remembers the focus, and `port_get_master_volume` returns 0
while the window is unfocused and the option is on. A volume already saved as 0 cannot be told from a choice and stays.

## Remap Range and Remap Deadzone ignored their ranges

`FloatSliderOptions::IsPercentage()` sets the range to 0..1, and both sliders called it after `Min` and `Max`. Remap Range
showed 0 to 100% instead of 50 to 150%, while `AnalogRemap.cpp` clamps to 0.5..1.5. They now call it first, as Internal
Resolution does.

## Options without effect in the Remix build

Hidden with `#ifndef REGION_REMIX` in `PortMenu.cpp`; the other builds keep them:

- Skip Results Screen: `scvsbattle.c` uses `gmRemixGameEndSelectScene` instead.
- Neutral Spawns on Dreamland: `scvsbattle.c` returns after `gmRemixNeutralSpawnApply`.
- Bonus Stages: `mnMapsCheckLocked` tests it only outside Remix.
- The eight unlock cheats: `lbBackupApplyCheats` always applies the Remix unlock masks.

## Checks

Remix build on Linux, offscreen:

- Under gdb, with volume 0.8 and the option on, calling the focus listener: 0.8 focused, 0 unfocused, 0.8 focused again, and 0.8 in
  a settings file saved while unfocused.
- The menu opens with the removed Cheats page as the last one used, with and without Search In Sidebar. Gameplay shows none of
  the hidden options, and Remap Range shows a saved 140%.

There is no automated test for these. Not run: a real focus change, Windows, macOS and the non-Remix builds.
