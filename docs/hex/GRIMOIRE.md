# Hex grimoire

Status: monitored by Chi. This file describes the HexCore companion on `main`: her form,
motion, poses, palette, earcons, voice defaults and UI tiers. The name is not decided
here; see the name table at the end for Chi to choose.

## Character sheet

### Form

HexCore is the default avatar mode (`AvatarMode.DEFAULT = AvatarMode.HEXCORE` in
`core/src/main/kotlin/dev/lattice/edge/avatar/AvatarMode.kt`). The face is drawn by
`TesseractHexCoreAvatar` in `app/src/main/kotlin/dev/lattice/edge/overlay/TesseractAvatar.kt`:

- a layered gunmetal well from `HexCoreTokens.gunmetal` to `HexCoreTokens.deepGunmetal`;
- two concentric waveform rings from cyan through the live mood colour to violet;
- an ice containment ring and an event-horizon void with a hot accretion ring and arcs;
- the procedural Lattice Core tesseract: 16 nodes and 32 edges from
  `app/src/main/kotlin/dev/lattice/edge/avatar/physics/TesseractAttractor.kt` and
  `TesseractAvatarState.kt`, with comet trails, depth-sorted nodes and rim arcs;
- a bottom-right status dot unless the host draws its own.

The fallback modes are `AvatarMode.ORB` (the legacy candy orb drawn in `AvatarViews.kt`)
and `AvatarMode.SPRITE` (a user-imported 8-row sprite atlas). `HexCoreState.kt` maps the
poses to five shader states (`STANDBY`, `WAVE`, `GENERATING`, `APPROVED`, `ERROR`) with
bloom capped at 0.26 and a frame budget of 8.3 ms.

### Motion

Core motion lives in `core/src/main/kotlin/dev/lattice/edge/avatar/AvatarMotion.kt`:

- Poses use `PoseMotion` timing from the pose frame count and FPS, a loop mode (`LOOP`,
  `PING_PONG`, `ONCE`), easing on the design-token cubic beziers (`STANDARD` is
  0.2, 0.0, 0.0, 1.0; `DECELERATE` is 0.0, 0.0, 0.0, 1.0), optional substeps and a
  pose crossfade.
- The continuous poses (`TALK`, `WAVE`, `GENERATING`) follow `MotionSample.u` on the
  30 Hz tick cap (`FrameClock.CONTINUOUS_MS = 33 ms` in `EdgeDock.kt`). `APPROVED` plays
  once and holds; `ERROR` and `IDLE` stay calm.
- Reduced motion returns `MotionSample.STILL` (frame 0, phase 0) and disables crossfades.
- The tesseract renderer advances on frame time with a fixed 1/120 s physics step and a
  3,400 ms wave phase. It pauses when the lifecycle is not resumed and freezes under
  reduced motion.

Autonomous roam lives in `core/src/main/kotlin/dev/lattice/edge/avatar/Roam.kt`:

- Speed is 40 to 80 dp/s. A move lasts 0.9 to 6 s and a rest lasts 2 to 6 s.
- The bubble stays inside the safe box (system bars, cutout and margin), moves at least
  25 percent of the safe width and at least 96 dp, and avoids the last two trail points
  within 96 dp (`RoamTrail.kt`).
- Position ticks at 30 Hz (`TICK_MS = 33`). A touch holds roam for 30 s
  (`TOUCH_HOLD_MS = 30_000`).
- `canMove` and `canReturn` stop roam when the switch is off, the bubble is hidden, a
  panel is open, the screen is off, Battery Saver is on, reduced motion is on, or the
  touch hold is active.

### Poses

Each pose is one row of the optional sprite atlas (`AvatarPose` in
`core/src/main/kotlin/dev/lattice/edge/avatar/AvatarPose.kt`).

| Pose | Label | Frames | FPS | Line | Earcon | HexCoreState |
| --- | --- | ---: | ---: | --- | --- | --- |
| `IDLE` | Idle | 4 | 5 | Here if you need me. | silent | `STANDBY` |
| `TALK` | Talking | 3 | 7 | Here is what I found. | silent | `APPROVED` |
| `WAVE` | Greeting | 3 | 6 | Hi Chi, I'm on. | `WAVE` | `WAVE` |
| `TUNING` | Tuning | 4 | 6 | Adjusting. | silent | `WAVE` |
| `APPROVED` | Done | 4 | 8 | Done. | `APPROVED` | `APPROVED` |
| `ERROR` | Error | 2 | 5 | That did not work. | `ERROR` | `ERROR` |
| `STANDBY` | Standby | 3 | 3 | Resting. Tap anytime. | `STANDBY` | `STANDBY` |
| `GENERATING` | Thinking | 6 | 10 | Working on it. | `GENERATING` | `GENERATING` |

## Palette

The `hex` group in `docs/design-tokens.json` (`components.hex`) holds these colours. Each
component token aliases a primitive colour token. `HexCoreTokens` in
`app/src/main/kotlin/dev/lattice/edge/ui/theme/AvatarTokens.kt` mirrors the values, and
`AvatarViews.kt`, `TesseractAvatar.kt` and `MotifMarks.kt` read them through the theme.
Pantone matches below are nearest, approximate. They are design references, not exact
ink recipes.

| Colour | Hex | Token | Nearest Pantone | Use |
| --- | --- | --- | --- | --- |
| Deep gunmetal | `#0B111A` | `components.hex.deep-gunmetal` | PMS Black 6 C (nearest, approximate) | Outer well, bubble fill, adaptive icon background |
| Gunmetal | `#111927` | `components.hex.gunmetal` | PMS 433 C (nearest, approximate) | Inner well gradient centre, Aero panel base |
| Cyan | `#38BDF8` | `components.hex.cyan` | PMS 298 C (nearest, approximate) | Waveform ring start, lattice stroke |
| Violet | `#C084FC` | `components.hex.violet` | PMS 257 C (nearest, approximate) | Waveform ring end, rim, prism accent |
| Ice | `#E0F2FE` | `components.hex.ice` | PMS 2707 C (nearest, approximate) | Specular core, inner lattice ink, containment ring |
| Launcher gold | `#E7B54A` | `components.hex.launcher-gold` | PMS 136 C (nearest, approximate) | Adaptive launcher icon hexagon |

The launcher gold sits on the deep gunmetal navy background. The legacy ORB renderer
(`AvatarMode.ORB`) keeps its own palette in `OrbPalette` in `ui/theme/AvatarTokens.kt`; it
is not part of the HexCore palette or the `hex` token group. The rejected Stitch and held PR 277
palettes are not used.

### Holographic rule

The prism finish must read as a thin-film sheen: pastel interference hue, slow hue shift
and a specular ice highlight. It must never read as a flag. The cyan and violet ring stops
are base stops only, not flat stripes. `thinFilm` and `PrismaticGlimmer` in
`app/src/main/kotlin/dev/lattice/edge/ui/theme/Aero.kt` implement that sheen for prism
surfaces. The HexCore tesseract rings (`TesseractAvatar.kt`) blend cyan, the live mood
colour and violet, with ice specular highlights and a voice-level waveform. A change that
turns a ring into a flat cyan-violet-cyan band or a multi-stripe flag is out of bounds.

## Sound and voice

Earcons are synthesised in code by `CompanionSounds` in
`core/src/main/kotlin/dev/lattice/edge/avatar/CompanionSounds.kt` (24,000 Hz, 16-bit mono
PCM, 400 ms cap, peak 0.22). The `Companion sounds` switch is off by default
(`DEFAULT_ENABLED = false`).

| Trigger | Sound | Duration |
| --- | --- | ---: |
| Pose `WAVE` | `WAVE` (rising fifth, C5 to G5) | 240 ms |
| Pose `GENERATING` | `GENERATING` (FM pulse, A4 to C#5) | 220 ms |
| Pose `APPROVED` | `APPROVED` (major triad, C5 to E5 to G5) | 280 ms |
| Pose `ERROR` | `ERROR` (descending tritone, E4 to Bb3) | 280 ms |
| Pose `STANDBY` | `STANDBY` (descending fifth, C5 to F4) | 340 ms |
| Pose `IDLE`, `TALK`, `TUNING` | silent | none |
| Bubble tap | `BUBBLE_TAP` (soft A5 blip) | 48 ms |
| Ask panel opens | `PANEL_OPEN` (480 Hz to 720 Hz glide) | 130 ms |

`CompanionSounds.canPlay` keeps every earcon silent when the switch is off, the ringer is
silent or vibrate, Do Not Disturb is on, a call is active, the overlay is hidden or not
showing, Battery Saver is on, TTS is speaking, or the Hub mic is listening. No sound plays
on a pose change into a pose that is already active.

Voice:

- **Default voice:** the on-device neural voice (`TtsProvider.NEURAL`), using the model's
  default voice and locale `en-US` (`ttsVoice = ""`). When no neural model is present or
  loading fails, routing falls back to the on-device system voice (`TtsProvider.SYSTEM`).
  Chatterbox is an optional remote provider and is never used in Private mode, offline,
  or for a screen or image turn.
- **Default rate:** 1.0 (normal), clamped to 0.5 to 2.0 by `TtsPrefs`.
- **Consent:** TTS is off by default (`ttsAutoSpeak = false`). Hex speaks only when the
  user asks to read a reply or turns on "Read replies aloud". Captions always carry the
  words.

## UI tiers

### Tier 1: static

- **Icon:** `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` and
  `ic_launcher_round.xml` (adaptive icon with background, foreground and monochrome
  layers); `app/src/main/res/drawable/ic_lattice_core_background.xml`,
  `ic_lattice_core_foreground.xml` and `ic_lattice_core_monochrome.xml`. The icon keeps
  the gold hexagon on the navy field.
- **Bubble:** `app/src/main/kotlin/dev/lattice/edge/overlay/AvatarViews.kt`
  (`AvatarFace`, `AvatarBubble`, `AvatarPanel`),
  `app/src/main/kotlin/dev/lattice/edge/overlay/AvatarOverlay.kt` (overlay window,
  pose state and tap and drag), and
  `app/src/main/kotlin/dev/lattice/edge/overlay/TesseractAvatar.kt` (the drawn face).
- **Hub core:** `app/src/main/kotlin/dev/lattice/edge/ui/HubScreen.kt` (`HubCore`,
  `HubStage`) and `app/src/main/kotlin/dev/lattice/edge/ui/HubVoiceUi.kt`
  (`DockedVal` when the voice core is active).

### Tier 2: dynamic

- **Mood rings:** `app/src/main/kotlin/dev/lattice/edge/ui/theme/MoodRing.kt`
  (`InstrumentMood`, `moodRing`),
  `app/src/main/kotlin/dev/lattice/edge/overlay/TesseractAvatar.kt` (mood rings and
  waveform rings), and `app/src/main/kotlin/dev/lattice/edge/overlay/AvatarOverlay.kt`
  (`moodForPose`).
- **Material You dynamic colour:** `app/src/main/kotlin/dev/lattice/edge/ui/theme/Theme.kt`
  (`LatticeEdgeTheme(dynamicColor = true)` selects `dynamicDarkColorScheme` or
  `dynamicLightColorScheme` on Android 12 and later). The parameter is off by default and
  no caller turns it on yet; it is available for the dynamic tier, not active on main.
- **Reduced motion:** `app/src/main/kotlin/dev/lattice/edge/ui/theme/Motion.kt`
  (`rememberReducedMotion`), `core/src/main/kotlin/dev/lattice/edge/avatar/AvatarMotion.kt`
  (`MotionSample.STILL` and zero crossfade),
  `core/src/main/kotlin/dev/lattice/edge/avatar/EdgeDock.kt` (`FrameClock` slows to 1 s
  and pins the first frame), `core/src/main/kotlin/dev/lattice/edge/avatar/Roam.kt`
  (`canMove` and `canReturn` return false),
  `app/src/main/kotlin/dev/lattice/edge/overlay/TesseractAvatar.kt` (freezes the
  tesseract and hides trails) and
  `app/src/main/kotlin/dev/lattice/edge/overlay/AvatarOverlay.kt`.

### Tier 3: interactive

- **Roam:** `core/src/main/kotlin/dev/lattice/edge/avatar/Roam.kt`,
  `core/src/main/kotlin/dev/lattice/edge/avatar/RoamTrail.kt`,
  `app/src/main/kotlin/dev/lattice/edge/overlay/AvatarOverlay.kt` (roam clock, touch hold
  and return to dock) and `app/src/main/kotlin/dev/lattice/edge/ui/StatusScreen.kt`
  (Roam switch and trail controls).
- **Hub dock:** `core/src/main/kotlin/dev/lattice/edge/avatar/EdgeDock.kt` (`DockEdge`,
  `EdgeDock`, `DragGate`, `OverlayGuard`),
  `app/src/main/kotlin/dev/lattice/edge/overlay/AvatarOverlay.kt` (edge snap and dock
  position), `app/src/main/kotlin/dev/lattice/edge/ui/HubVoiceUi.kt` (`DockedVal`,
  `HubVoiceStrip`) and `app/src/main/kotlin/dev/lattice/edge/ui/HubScreen.kt`.
- **Assist panel from PR 338:** `app/src/main/kotlin/dev/lattice/edge/assist/HexCoreAssist.kt`
  (`HexCoreVoiceService`, `HexCoreSessionService`, `HexCoreRecognitionService`,
  `HexCoreAssistSession`, `AssistHandoff`),
  `app/src/main/kotlin/dev/lattice/edge/assist/HexCoreAssistActivity.kt` (the panel),
  `app/src/main/kotlin/dev/lattice/edge/overlay/ScreenContextSession.kt` (shared screen
  ask gate), `core/src/main/kotlin/dev/lattice/edge/assist/AssistNodes.kt` (400 node and
  depth 64 caps), `app/src/main/res/xml/hexcore_voice_interaction.xml` and
  `app/src/main/res/values/themes.xml` (`Theme.LatticeEdge.Assist`).
- **Voice levels:** `core/src/main/kotlin/dev/lattice/edge/voice/HubVoice.kt`
  (`HubVoice.shown`, `pcmLevel`), `app/src/main/kotlin/dev/lattice/edge/voice/AudioLevels.kt`,
  `app/src/main/kotlin/dev/lattice/edge/ui/HubVoiceUi.kt` (mic and speaker rings),
  `app/src/main/kotlin/dev/lattice/edge/tts/PcmPlayer.kt` (speaker level from PCM),
  `app/src/main/kotlin/dev/lattice/edge/overlay/TesseractAvatar.kt` (`level` waveform
  amplitude) and `app/src/main/kotlin/dev/lattice/edge/overlay/AvatarViews.kt` (`level`).

## Name: Val or HexCore

The code mixes two names. This file does not choose one; Chi decides. In this folder `Hex`
names the document and the character shorthand from the design spec, not a third choice
in the Val versus HexCore question. The third string `pHi` is the current default display
name for `AvatarMode.HEXCORE` in `CompanionName.kt`.

Counts below are occurrences outside `docs/hex/`. The `HexCore` column counts the text
`HexCore`, including identifiers such as `HexCoreTokens` and `HexCoreState`. The `Val`
column counts the standalone word `Val` only, so identifiers such as `DockedVal` and
`ValGuardService` are listed in the files where they occur but are not added to the count.

### User-visible name surfaces

| Surface | Current text or value | Where |
| --- | --- | --- |
| Assistant service labels | `HexCore` | `app/src/main/AndroidManifest.xml` (`HexCoreVoiceService`, `HexCoreRecognitionService`) |
| Assist panel title | `HexCore` | `app/src/main/kotlin/dev/lattice/edge/assist/HexCoreAssistActivity.kt` |
| Avatar mode label | `HexCore` | `core/src/main/kotlin/dev/lattice/edge/avatar/AvatarMode.kt` (`HEXCORE("HexCore")`) |
| Companion default name in HexCore mode | `pHi` | `core/src/main/kotlin/dev/lattice/edge/avatar/CompanionName.kt` (`HEXCORE_DEFAULT`) |
| Companion fallback name in other modes | `Val` | `core/src/main/kotlin/dev/lattice/edge/avatar/CompanionName.kt` (`DEFAULT`) |
| Hub echo fallback label | `Val` | `app/src/main/kotlin/dev/lattice/edge/ui/HubVoiceUi.kt` |
| Overlay feature name in docs | `Val everywhere` | `docs/VAL_OVERLAY.md`, `README.md` |
| Token descriptions and names | `HexCore` | `docs/design-tokens.json` (`hexcore-*` primitives and `components.hex`) |
| Screen guard service and accessibility XML | `ValGuardService`, `Val screen guard` | `app/src/main/kotlin/dev/lattice/edge/overlay/ScreenGuard.kt`, `app/src/main/res/xml/val_screen_guard.xml` |
| Display name at runtime | user setting, default `pHi` or `Val` | `app/src/main/kotlin/dev/lattice/edge/ui/StatusScreen.kt`, `SettingsScreen.kt` |
| Notification actions | `Hide <name>` / `Show <name>` | `app/src/main/kotlin/dev/lattice/edge/service/AssistantService.kt` |

### Every file with the name

| File | `Val` | `HexCore` |
| --- | ---: | ---: |
| `README.md` | 2 | 1 |
| `app/src/main/AndroidManifest.xml` | 3 | 8 |
| `app/src/main/kotlin/dev/lattice/edge/AppGraph.kt` | 1 | |
| `app/src/main/kotlin/dev/lattice/edge/assist/HexCoreAssist.kt` | | 11 |
| `app/src/main/kotlin/dev/lattice/edge/assist/HexCoreAssistActivity.kt` | | 4 |
| `app/src/main/kotlin/dev/lattice/edge/avatar/physics/TesseractAttractor.kt` | | 1 |
| `app/src/main/kotlin/dev/lattice/edge/avatar/physics/TesseractAvatarState.kt` | | 1 |
| `app/src/main/kotlin/dev/lattice/edge/chat/ChatRepository.kt` | 1 | |
| `app/src/main/kotlin/dev/lattice/edge/data/SettingsRepository.kt` | 1 | 4 |
| `app/src/main/kotlin/dev/lattice/edge/overlay/AvatarOverlay.kt` | 1 | |
| `app/src/main/kotlin/dev/lattice/edge/overlay/AvatarViews.kt` | 1 | 7 |
| `app/src/main/kotlin/dev/lattice/edge/overlay/ScreenGuard.kt` | 5 | |
| `app/src/main/kotlin/dev/lattice/edge/overlay/TesseractAvatar.kt` | | 15 |
| `app/src/main/kotlin/dev/lattice/edge/service/AssistantService.kt` | 4 | |
| `app/src/main/kotlin/dev/lattice/edge/tts/PcmPlayer.kt` | 1 | |
| `app/src/main/kotlin/dev/lattice/edge/ui/ChatScreen.kt` | 3 | 2 |
| `app/src/main/kotlin/dev/lattice/edge/ui/HubScreen.kt` | 1 | |
| `app/src/main/kotlin/dev/lattice/edge/ui/HubVoiceUi.kt` | 10 | |
| `app/src/main/kotlin/dev/lattice/edge/ui/MainActivity.kt` | 1 | |
| `app/src/main/kotlin/dev/lattice/edge/ui/SettingsScreen.kt` | 2 | |
| `app/src/main/kotlin/dev/lattice/edge/ui/StatusScreen.kt` | 1 | 3 |
| `app/src/main/kotlin/dev/lattice/edge/ui/components/MotifMarks.kt` | | 6 |
| `app/src/main/kotlin/dev/lattice/edge/ui/memory/MemoryKit.kt` | 1 | |
| `app/src/main/kotlin/dev/lattice/edge/ui/theme/AvatarTokens.kt` | | 3 |
| `app/src/main/kotlin/dev/lattice/edge/ui/theme/ColdOccult.kt` | | 1 |
| `app/src/main/kotlin/dev/lattice/edge/voice/AudioLevels.kt` | 1 | |
| `app/src/main/res/drawable/ic_lattice_core_foreground.xml` | | 1 |
| `app/src/main/res/xml/hexcore_voice_interaction.xml` | | 3 |
| `app/src/main/res/xml/val_screen_guard.xml` | 2 | |
| `app/src/test/kotlin/dev/lattice/edge/ui/ScreenShots.kt` | | 2 |
| `core/src/main/kotlin/dev/lattice/edge/avatar/AvatarMode.kt` | | 2 |
| `core/src/main/kotlin/dev/lattice/edge/avatar/AvatarPose.kt` | 1 | |
| `core/src/main/kotlin/dev/lattice/edge/avatar/CompanionName.kt` | 3 | 7 |
| `core/src/main/kotlin/dev/lattice/edge/avatar/CompanionSounds.kt` | | 1 |
| `core/src/main/kotlin/dev/lattice/edge/avatar/EdgeDock.kt` | 3 | |
| `core/src/main/kotlin/dev/lattice/edge/avatar/HexCoreState.kt` | | 6 |
| `core/src/main/kotlin/dev/lattice/edge/ime/ImeRouterPolicy.kt` | 1 | |
| `core/src/main/kotlin/dev/lattice/edge/screen/ScreenCloud.kt` | 2 | |
| `core/src/main/kotlin/dev/lattice/edge/voice/HubVoice.kt` | 8 | |
| `core/src/test/kotlin/dev/lattice/edge/architecture/HexBoundaryTest.kt` | | 1 |
| `core/src/test/kotlin/dev/lattice/edge/avatar/AvatarModeTest.kt` | 2 | 5 |
| `core/src/test/kotlin/dev/lattice/edge/avatar/CompanionNameTest.kt` | 2 | |
| `core/src/test/kotlin/dev/lattice/edge/avatar/HexCoreStateTest.kt` | | 23 |
| `core/src/test/kotlin/dev/lattice/edge/voice/HubVoiceTest.kt` | 1 | |
| `docs/DESIGN.md` | | 3 |
| `docs/E2E_PIXEL.md` | 3 | |
| `docs/HEXCORE_CHARACTER_SPEC.md` | 3 | 1 |
| `docs/HEX_ARCHITECTURE_REVIEW.md` | 1 | |
| `docs/HEX_PRODUCTION_LINE.md` | | 1 |
| `docs/IMPLEMENTATION_PLAN.md` | 2 | 11 |
| `docs/PROJECT_BOARD.md` | | 1 |
| `docs/RESEARCH.md` | | 4 |
| `docs/SPEC.md` | | 3 |
| `docs/VAL_OVERLAY.md` | 24 | |
| `docs/assistant-route.example.json` | | 4 |
| `docs/assistant-route.v1.schema.json` | | 4 |
| `docs/atlas/README.md` | 1 | |
| `docs/design-tokens.json` | | 20 |
| `docs/lab/hexcore-tesseract-testbed.html` | | 4 |
| `docs/ontology/README.md` | 2 | 2 |
| `docs/ontology/board.json` | | 1 |
| `docs/ontology/curated.json` | 8 | 8 |
| `docs/ontology/ontology.json` | 8 | 47 |
| `docs/ontology/ontology.mmd` | 1 | |
| `docs/plans/CONNECTIONS-PLAN.md` | | 2 |
| `docs/research/android-edge-ai-kb-2026-12-13/ASSISTANT.md` | | 15 |
| `docs/research/android-edge-ai-kb-2026-12-13/ONTOLOGY.md` | | 3 |
| `docs/research/android-edge-ai-kb-2026-12-13/SOURCES.md` | | 1 |
| `docs/research/google-assistant-surface-2026-12-14.md` | | 19 |
| `docs/ui/lattice_edge_precision_ui_design_system.md` | | 1 |
| `fixtures/tesseract/TesseractConstants.kt` | | 1 |
| `scripts/pixel-e2e.ps1` | 9 | |

## Monitoring

- `.github/CODEOWNERS` names Chi (`@Alphav00`) for `docs/hex/`.
- `tools/check_hex_docs.py` runs in CI (`.github/workflows/android.yml`). It checks that
  every hex colour in this file exists in `docs/design-tokens.json`, that every palette
  row matches its token and marks its Pantone match as nearest, approximate, and that the
  `SOUL.md` small-model block has at most 3 lines of at most 200 characters each.
