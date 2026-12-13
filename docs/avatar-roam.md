# Hex roam on screen — design

Status: accepted and built.
Date: 2026-12-13.
Scope: `lattice-edge` Android app, avatar overlay (`AvatarOverlay`, `AvatarViews`).

## Intent

Let Hex move across the whole screen by itself, over other apps, when the user turns it on.

## Behaviour

- One switch in Status, Companion panel: "Roam on screen". Off by default. It stays visible; its detail line says when "<name> everywhere" is off.
- When on, Hex picks a point inside the safe area, glides to it, rests 2–6 s, then repeats.
- Speed 40–80 dp/s. A move lasts 0.9–6 s. Position updates at 30 Hz (33 ms), not the display refresh rate.
- Safe area = the screen minus the system bars and the display cutout on all four sides, minus the 6 dp edge margin.
- A touch cancels the current move at once and holds roaming for 30 s, so a tap always lands. Drag works as now: past the touch slop, then snap to the nearest edge; roam resumes from there.
- No motion while: the panel is open, the bubble is hidden (call, password field, full screen), the screen is off, Battery Saver is on, or Remove animations is on (animator or transition scale 0).
- The resting spot is not saved while roaming. The saved dock spot changes only on a drag. After hide and show, Hex starts from the saved dock.

## Why these rules

- Edge-to-edge and cutouts: stay inside `WindowInsets.systemBars()` and `displayCutout()`.
- Motion: opt-in, and it stops for people who remove animations. Movement never carries meaning.
- Battery: no frame loop while resting or paused; no wakelock; 30 Hz cap.
- Overlay trust: the window stays small and touchable. No `FLAG_NOT_TOUCHABLE` and no pass-through touches, so the Android 12+ untrusted-touch rule does not apply. Apps that hide overlays (`HIDE_OVERLAY_WINDOWS`) still win.
- Accessibility: 48 dp target stays; the TalkBack label is unchanged; touch and focus stop the motion.

## Implementation

- New pure Kotlin `core/.../avatar/Roam.kt`: target picker (seeded `Random`), ease-in-out path, duration, and the pause rules. JVM tests cover bounds, distance, duration and the rules.
- `AvatarOverlay`: one `roamJob` that reads and writes `bubbleParams.x/y`. It runs only when the switch and all pause rules allow it. `screen()` learns the left and right insets.
- `SettingsRepository`: `avatarRoam: Boolean = false`, key `avatar_roam`, setter `setAvatarRoam`.
- `StatusScreen`: one `ToggleRow` in the Companion panel.
- Tests: `RoamTest` for the safe box, minimum move, duration floor and ceiling, ease endpoints, and the pause rules.

## Not in this change

- No new permissions. No change to the service or the notification.
- No path history, no "return home" animation.
- No motion while the panel is open.

## Rollout

Draft PR on `feat/avatar-roam`. The CI build is the check. The switch is off by default, so current behaviour does not change until it is on.
