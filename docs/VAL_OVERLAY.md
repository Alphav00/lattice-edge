# Val everywhere — always-on avatar overlay

Lattice Edge can show **Val**, an avatar that floats over every app: the "Complete System Overlay" (mockup 3) from the Lattice Edge × Candy Cockpit avatar mockups. It is **off by default** and stays off until you turn on **Val everywhere** on the Status screen and allow "Display over other apps". The same code also ships as a standalone fork, [lattice-edge-val](https://github.com/Alphav00/lattice-edge-val) (`dev.lattice.edgeval`), which installs beside this app.

## What it does

- A bubble (60 dp by default, 48 to 120 dp in Status) drawn with `TYPE_APPLICATION_OVERLAY`, owned by the existing `specialUse` foreground service (`AssistantService`). Val is on screen only when all three hold: the always-on assistant runs, **Val everywhere** is on, and "Display over other apps" is granted.
- **Tap** opens a panel: ask Val without leaving the app. It goes through the same `ChatRepository.send` path as the app and the notification reply, so the router (Nano / Gemma / GGUF / OWUI) and the shared chat history are unchanged. **Cancel** stops a running ask, **Copy** copies the answer. A failed ask keeps the question in the field. An ask sent while another reply runs says it is waiting.
- The panel never takes more than 60% of the screen height. **Back** or a tap outside it closes it. A finished answer is cleared when the panel closes.
- **Drag** (past the system touch slop) moves the bubble. On release it snaps to the nearest edge and remembers edge and height (the Candy Cockpit v3.4.0 pill edge-snap, ported). Rotation keeps the edge and relative height.
- **Long-press** opens the app. TalkBack sees the bubble as one button, "Val, <state>", with the same tap and long-press actions.
- **Kill switches:** the Status toggle, **Hide Val** in the panel, and **Hide Val / Show Val** on the assistant notification.
- Val's pose follows the assistant: wave on start or touch, tuning while you type a question, thinking while any reply streams (app, notification or panel), talk on a reply, error on any failed reply (app and notification too), done when you copy an answer, idle, then standby after 90 s quiet. Every pose has a producer, so every atlas row is used.
- One sprite clock drives bubble and panel. It stops while the screen is off and drops to one frame a second, first frame only, under Battery Saver or reduced motion (animator or transition scale 0).

## Name and size

- **Name your companion** (Status, #108): every label that said "Val" uses the saved name: the panel header, the "Ask <name>…" field, the **Hide <name>** pill (just **Hide** past 12 characters, so the row fits), the TalkBack label, the copied-answer clip label, the notification's **Hide / Show <name>** action and the Status texts. Blank brings back "Val". Names are cleaned before saving (`CompanionName.normalize` in `:core`): control and bidi-override characters dropped, spaces collapsed, ends trimmed, at most 24 characters, emoji and accents kept.
- The Accessibility service's label is **Lattice screen guard**, not the companion's name: Android reads that label from a static resource, so it cannot follow a runtime setting.
- **Bubble size** slider: 48 to 120 dp in 4 dp steps, default 60 (`EdgeDock.bubbleDp`). The bubble resizes live, keeps its edge and relative height, and stays on screen; an open panel closes.

## When Val hides by herself

| Situation | How it is detected | Needs |
|---|---|---|
| Phone or VoIP call | `TelephonyCallback` call state; without the grant, the audio mode (in call / in communication / ringing) | Optional `READ_PHONE_STATE` ("Allow" on Status) |
| Password field has focus | "Lattice screen guard" Accessibility service: focus and window-change events only, checks `isPassword`, reads no text on this path | Optional, turned on by hand in Accessibility settings. A sideloaded APK first needs App info > ⋮ > Allow restricted settings |
| Full-screen video or games | Same screen guard: the active app window covers the display and no system bar window is on screen | Same opt-in Accessibility service |

## Screen context (#123, slice 1)

Off by default. **Settings > Use the screen in answers** lets Val read the visible text of the app under her when you ask her something. It needs the Lattice screen guard turned on in Accessibility; otherwise the panel says screen context is unavailable.

- **When:** the text is read each time you send a question from the panel (at send time, off the main thread, from the app behind the panel), and only if the setting is on. Opening the panel reads nothing. Nothing is read in the background. The snapshot lives for that one ask and is never stored.
- **Skipped:** password fields, views an app marks sensitive, the field you are typing in, Lattice itself, apps on the never-AI list and apps on the built-in screen deny list (banking, payments, health, password managers and authenticators; a stored `screenDenyList` overrides it, but there is no screen to edit it yet). If the focused field is a password or sensitive field, nothing is read. Card numbers, ID numbers and one-time codes are masked.
- **Where it goes:** on this phone, unless you allow the app. With the setting on, Val's panel shows a line "<app> screen to Open WebUI" with an **Off/On** pill for the app behind it. Turning it on shows a warning first and needs **Allow**; it stores a per-app `SCREEN` cloud rule. Then, when an answer for that app goes to Open WebUI (route mode and fallback decide that, as for any chat turn), its screen text goes too. **Settings > Use the screen in answers** lists the allowed apps, each with **Remove**. The switch is not shown while Private mode is on, or for Lattice, never-AI and deny-listed apps. Allow-everywhere and `*` rules do not count, and Private mode beats every rule. The Router keeps Open WebUI out of the run again for any turn whose screen text may not leave the phone, fallbacks and pins included. A turn that carries screen text runs without tools, and it is not saved as a chat in Open WebUI.
- **Saved chats:** the question and the on-device answer of a screen turn are saved in the chat but marked on-device only. Open WebUI never gets those rows in later history, and a later on-device reply that saw them is marked too. Engine error text on a screen turn is replaced by a fixed line.
- **Masking is best effort:** card numbers and codes near code words are masked; phone numbers, emails, addresses and similar are not, in the on-device and the Open WebUI copy alike (Chi's choice, 2026-12-09).
- **Size:** per engine, 600 characters for Gemini Nano, 1600 for Gemma and GGUF, 4000 for Open WebUI. The context budget trims the screen block before the system prompt, memory or the question.
- **Not covered yet:** the keyboard still reads only its own field. FLAG_SECURE does not hide a window from accessibility, so the deny list and never-AI list matter. Android 17 Advanced Protection can switch the service off; the panel then says screen context is unavailable. A full Play prominent-disclosure screen and a screen to edit the deny list are follow-ups.

While hidden the panel closes and the sprite clock stops. Both windows come back when the reason clears.

## Turning it on

1. Status → turn on **Val everywhere** (off by default; turning it on also starts the always-on assistant and asks for notifications).
2. Android opens "Display over other apps": allow it for Lattice Edge. Declining is a complete outcome: the app and keyboard work as before, and Val is never asked again until you tap **Grant**.
3. Back in the app, Val appears.
4. Optional: **Allow** phone state and turn on **Lattice screen guard** in Accessibility, from the same panel.

## Roam memory and return to dock

**Roam on screen** is off by default. When it is on, Hex remembers the eight newest targets as fractions of the safe box, and each new target stays at least 96 dp from the two newest. A rotation, inset or cutout change clamps those fractions to the live safe box.

**Forget trail** appears in the Companion panel while Roam is on with a saved trail. It clears the trail and leaves Roam on. Turning Roam off also clears the trail, then glides Hex back to the saved dock edge and Y. A touch, a hidden bubble, an open panel, screen off, Battery Saver or Remove animations cancels that return. The trail stores no screen text or personal content.

## Avatar art

The APK ships an original, code-drawn candy orb (no image assets). To use your own sprite, tap **Import sprite** on Status and pick a PNG of exactly **1152 × 2304 px**: 6 columns × 8 rows of 192 × 288 cells, rows in this order: idle (4 frames), talk (3), wave (3), tuning (4), done (4), error (2), standby (3), thinking (6). This is the Candy Cockpit workbench atlas layout. The bubble shows the 148 px portrait crop at (22, 14) in each cell. The file stays in app storage on the phone and is never committed or uploaded.

## Code map

| File | Role |
|---|---|
| `core/.../avatar/AvatarPose.kt` | Poses, frame timing, atlas grid geometry |
| `core/.../avatar/AvatarMood.kt` | Pure pose reducer (signals in, pose out, timeouts) |
| `core/.../avatar/EdgeDock.kt` | Edge snap, inset clamp, stored height fraction |
| `core/.../avatar/Roam.kt` | Roam target, trail point, home target and pause rules |
| `core/.../avatar/RoamTrail.kt` | Bounded eight-point trail, encode/decode and safe-box clamping |
| `app/.../overlay/AvatarOverlay.kt` | WindowManager bubble + ask panel, roam clock and return to dock |
| `app/.../data/SettingsRepository.kt` | Roam switch and trail persistence |
| `app/.../overlay/AvatarViews.kt` | Compose: orb, atlas portrait, bubble, panel |
| `app/.../overlay/AvatarAtlasStore.kt` | Import/validate/load the optional atlas |
| `service/AssistantService.kt` | Shows/hides the overlay, feeds chat activity into the pose |
| `ui/StatusScreen.kt` | "Val everywhere" toggle, Grant, Import sprite, Roam switch and Forget trail |

## Out of scope for this PR

- **Candy Cockpit deck in the panel** (Light / Pulse / Templates / Inbox / Telemetry, Braille Pulse, MacroView / Library / DiffDeck). The panel is ask-only. The pill edge-snap, candy palette and atlas layout are the only Cockpit pieces ported. The deck is the next follow-up.
- **Strip and drawer homes for Val inside the keyboard**, which the mockups suggest shipping before the overlay.
- **Drag-to-hide, timed snooze, muted state.**
- **Banking or other `FLAG_SECURE` screens without a password field:** Android gives other apps no way to see `FLAG_SECURE`, so Val hides there only if a password field has focus.
- **Avatar choice:** the face is the built-in orb or an imported sprite sheet. Pose lines are still hard-coded.

## Pixel 10 test, build 123350d (2026-12-08)

Passed: grant / decline / revoke, tap, tap with wobble, drag and snap to both edges, position kept after restart, rotation, long-press, panel height, Back, main-chat poses, notification and panel kill switches. Found and fixed after that run: full-screen video was not detected and Val stayed hidden after picture-in-picture (insets approach replaced by the screen guard), stale TalkBack label, notification permission never requested from the Val toggle.

Known limits:
- **Gemini Nano refuses requests from the overlay** (`ErrorCode 30, background usage is blocked`): AICore serves only the foreground app. Panel asks need Gemma, GGUF or Open WebUI, or open the app.
- A panel question goes into the current chat (shared history), so it shows in the app's chat too.

## Not verified

- Still unobserved on the device: tap-outside close, Cancel, the Copy pose, calls, the password and full-screen guard, Battery Saver, TalkBack.
- No battery figure yet: needs a 24-hour soak with the overlay on.
- Play Protect may flag an app that holds draw-over-apps, an Accessibility service and phone state together.

## Feedback signals and motion spec (#116, #130, core only)

The pure model in `:core` now has the rules the panel will use; the overlay does not call them yet.

- **Signals:** `Dismissed` (quiet, back to idle), `Retried` (tuning, then `Busy`) and `PinSkill` (approved) join `Kept`. All keep the thinking lock. No new pose, so Candy sheets still fit.
- **Feedback events:** `FeedbackLedger` turns one answer into at most one judgement: Kept and Pinned may both fire, a close after either emits nothing, Retried supersedes Dismissed, error answers emit nothing. `FeedbackEvent` holds enums and numbers only (kind, answer number, time, local or remote, macro, dwell bucket), never prompt or answer text. Rewards: Kept +1, Pinned +1, Retried -1, Dismissed -0.5, and a Dismissed under 2 s counts 0. Events stay in memory and the debug log.
- **Pin:** pins the selected quick-macro chip. No text is stored.
- **Motion:** `AvatarMotion.kt` holds loop modes, easing (the `design-tokens.json` curves), `PoseMotion.sample` (frame, next frame, blend, phase `u`), the crossfade alpha and the built-in orb defaults. Smooth motion is for the orb and for fades between poses; sprite frames stay crisp. the new `FrameClock.intervalMs` overload that takes a `PoseMotion` ticks at most 30 times a second while tweening or crossfading and follows frame boundaries otherwise.
- **Later (UI slice):** Retry and Pin buttons, drawing from `MotionSample`, the crossfade layer, and `Dismissed` from `closePanel()`.
