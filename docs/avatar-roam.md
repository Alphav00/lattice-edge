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
- The last eight targets are saved as fractions of the safe box, newest last. When a ninth arrives the oldest drops.
- A new target stays at least 96 dp from the two most recent trail points.
- Turning Roam off clears the trail and glides Hex back to the saved dock edge and Y. The return stops on a touch, a hidden bubble, an open panel, screen off, Battery Saver or Remove animations. It does not write the dock and does not add a trail point.
- **Forget trail** in the Companion panel clears the saved trail without turning Roam off. A rotation, inset or cutout change maps the fractions into the live safe box and clamps them.

## Why these rules

- Edge-to-edge and cutouts: stay inside `WindowInsets.systemBars()` and `displayCutout()`.
- Motion: opt-in, and it stops for people who remove animations. Movement never carries meaning.
- Battery: no frame loop while resting or paused; no wakelock; 30 Hz cap.
- Overlay trust: the window stays small and touchable. No `FLAG_NOT_TOUCHABLE` and no pass-through touches, so the Android 12+ untrusted-touch rule does not apply. Apps that hide overlays (`HIDE_OVERLAY_WINDOWS`) still win.
- Accessibility: 48 dp target stays; the TalkBack label is unchanged; touch and focus stop the motion.

## Implementation

- `core/.../avatar/Roam.kt`: target picker (seeded `Random`), avoid list, ease-in-out path, duration, trail point, home target and the pause rules.
- `core/.../avatar/RoamTrail.kt`: `RoamPoint` and `RoamTrail`. The cap is eight, the oldest drops first, encode/decode use locale-independent fractions, and malformed points are skipped.
- `AvatarOverlay`: one `roamJob` that reads and writes `bubbleParams.x/y` and one `roamHomeJob` for Roam-off. It saves the trail through the app scope. `screen()` learns the insets and cutout.
- `SettingsRepository`: `avatarRoam: Boolean = false`, `avatarRoamTrail: String = ""`, keys `avatar_roam` and `avatar_roam_trail`, plus `setAvatarRoamTrail` and `clearAvatarRoamTrail`. Roam-off removes the trail.
- `StatusScreen`: one `ToggleRow`, and one **Forget trail** `PillButton` when Roam is on with a saved trail.
- Tests: `RoamTest` for the safe box, minimum move, duration and pause rules; `RoamTrailTest` for the cap, last-two avoidance, fraction clamping and the home target; `SettingsRepositoryTest` for restart persistence and both clear paths.

## Not in this change

- No new permissions. No change to the service or the notification.
- No atlas renderer changes and no new image assets; that is a separate follow-up.
- No screen text or personal content is stored. The trail holds only safe-box fractions.
- No motion while the panel is open.

## Rollout

Draft PR on `feat/hex-roam-memory`, stacked on the ontology branch so the flow and board stay current. The switch is off by default, so current behaviour does not change until it is on. The device run of the touch, cutout, rotation and Battery Saver cases is still pending.
