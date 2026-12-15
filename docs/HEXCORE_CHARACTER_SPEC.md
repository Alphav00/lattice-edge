# Hex character design spec

**Status:** design proposal. This document changes no app code and adds no assets.
**Date:** 2026-12-14
**Character:** Hex, the opt-in companion of Lattice Edge.
**Name note:** AVD means Android Virtual Device. It is the test emulator, not the character.

## 1. Intent

Hex is a small floating 4D cube with a metallic voice and a playful, intrusive streak. She is the
one expressive element on the screen. The rest of the interface stays calm.

The design has one hero moment: the Material portal that summons her. Every other motion is quiet
and repeatable. The user can mute her, calm her, or dismiss her at any time.

## 2. Sources and tags

| Tag | Source | Rule used here |
| :--- | :--- | :--- |
| `[M3-E]` | [Start building with Material 3 Expressive](https://m3.material.io/blog/building-with-m3-expressive) | Shape variety and morphing, dynamic color, emphasized type, motion springs, component flexibility, one or two hero moments. |
| `[M3-M]` | [Motion physics system](https://m3.material.io/styles/motion/overview) | Expressive and standard schemes, spatial springs for movement and rotation, effects springs for color and opacity, fast/default/slow speeds. |
| `[A11Y]` | [Design for vision and motor skill](https://developer.android.com/design/ui/mobile/guides/foundations/accessibility) | Body text at least 12 sp, 4.5:1 text contrast, 3:1 non-text contrast, 48 dp touch targets, semantics, no gesture-only actions, haptics as an extra channel. |
| `[LAYOUT]` | [Layout basics](https://developer.android.com/design/ui/mobile/guides/layout-and-content/layout-basics) | Honor safe areas, keep inputs visible, keep essential actions reachable, group related content, do not overwhelm with actions. |
| `[MOBILE]` | [Design for mobile](https://developer.android.com/design/ui/mobile) | Use Android foundations, styles, layout, behavior, components, home-screen patterns and accessibility guidance together. |
| `[LOCAL]` | This repository | The existing roam rules and the 400-node, depth-64 assist walk. |

The M3 Expressive blog reports 46 studies with more than 18,000 participants. It says expressive
designs score higher on playfulness, energy, creativity and friendliness, and that users spot key
UI elements up to four times faster. Those findings support the intent, but they do not prove that
Hex is usable. The acceptance tests in section 9 do that.

## 3. Material rules

| Rule | What Hex must do |
| :--- | :--- |
| Shape variety `[M3-E]` | Mix a classic hexagon with an abstract tesseract. Use shape morph for state changes. Do not let the small shape make an essential action look less important. |
| Rich color `[M3-E]` | Use dynamic primary, secondary and tertiary roles. Keep contrast. Never use color as the only signal. |
| Emphasized type `[M3-E]` | Use one emphasized label for the portal. Keep body text at 12 sp or larger. |
| Fluid motion `[M3-E]` `[M3-M]` | Use spatial springs for position, rotation, size and corners. Use effects springs for color and opacity. Use the expressive scheme for the portal and the standard scheme for utility motion. |
| Component flexibility `[M3-E]` | Use standard Material controls for the settings: a FAB, button group, slider and switches. Do not build custom controls for standard actions. |
| One hero moment `[M3-E]` | The portal is the only hero moment. Do not repeat its animation on every screen. |
| Safe layout `[LAYOUT]` `[MOBILE]` | Keep Hex inside the safe area. Do not cover the keyboard, text fields, system bars or cutouts. |
| Accessible interaction `[A11Y]` | Every action has a 48 dp target and a visible control. No action is gesture-only. |

## 4. Tesseract anatomy

Each row maps one part of Hex to a guideline and a testable constraint.

| Aspect | Guideline | Constraint |
| :--- | :--- | :--- |
| Outer silhouette | `[M3-E]` Use a variety of shapes and the 35-shape library. Shape can set the tone, but a small shape must not weaken an essential action. | Hex is decorative. She never replaces a button. Her 2D silhouette morphs among three approved forms: hexagon at rest, rounded square while listening, six-point star while speaking. |
| 4D frame | `[LAYOUT]` Group related content and do not overwhelm the view. | The frame has 16 vertices, 32 edges and 8 cells. Draw no more than 3 cell faces at once. Hidden edges stay at 20% opacity. |
| Edge stroke | `[A11Y]` Keep at least 3:1 contrast between surfaces and non-text elements. Use more than one visual affordance. | 1.5 dp stroke at rest, 2 dp when active. Keep 3:1 against the app behind it. Add a 1 dp surface outline on busy backgrounds. State also changes shape, not only color. |
| Cell faces | `[M3-E]` Use surface tones to create hierarchy. | Faces use surface container tones at 20% to 40% opacity. No text inside the cube. The accent lives on the edges and the portal ring. |
| Rotation | `[M3-M]` Use a spatial spring for rotation. Use the slow speed for a large element. | One slow spatial spring. 3 s to 6 s per revolution at idle. Stop when reduced motion is on. No constant fast spin. |
| Morph | `[M3-E]` Shape morph is a built-in expressive transition. | Morph only on a state change: idle to summon, summon to speak, speak to dismiss. One morph at a time. Use a 300 ms to 500 ms visual target. Reverse it on dismiss. |
| Pulse | `[M3-M]` Use spatial springs for size and effects springs for opacity. | Scale from 1.0 to 1.08 at speech onset. At most 2 pulses per phrase. No strobe. Stay below 3 flashes per second. |
| Color | `[M3-E]` `[A11Y]` Use dynamic color roles and keep text contrast at 4.5:1. | Edges use primary. The portal glow uses tertiary. Error uses the error role. Never color alone; pair it with a shape or icon. Test light, dark and high-contrast themes. |
| Portal glow | `[M3-E]` Use one or two hero moments. Too many moments overwhelm. | The portal is the only hero moment. Use three rings at most. Glow opacity stays at 30% or less. No full-screen flash. |
| Depth and parallax | `[LAYOUT]` Honor cutouts, edge-to-edge insets, keyboards and system bars. Do not hide inputs. | Hex stays inside the safe box. No parallax over text fields, the keyboard, dialogs or system bars. Z-order stays below dialogs and the input method. |
| Idle roam | `[LAYOUT]` `[LOCAL]` Keep essential interactions reachable and do not hide inputs. | Roam inside the safe box, at least 96 dp from any touch target. Move at 40 dp/s to 80 dp/s; the chaotic band may propose 120 dp/s after a device test. Rest for 1.5 s to 5 s. Stop when the panel opens, the keyboard is up, the screen is off, Battery Saver is on, or reduced motion is on. |
| Glide | `[M3-M]` Use a spatial spring and the default speed. Motion must be predictable. | Use a spring path, not a straight line. Cap the speed at 80 dp/s, or 120 dp/s only in the tested chaotic band. Retarget when the user touches her. Never overshoot into an unsafe area. |
| Rest | `[M3-M]` Most motion uses the default speed. Avoid constant motion. | Rest for 2 s to 6 s. Idle micro-motion stays at 2 dp or less. After three roam cycles with no interaction, settle and stop. |
| Touch and drag | `[A11Y]` Use a 48 dp touch target even when the visual is smaller. Do not rely on gestures. | The hit area is at least 48 dp. Tap opens the portal. Long-press drags her. A visible menu offers the same actions. Give one haptic tick on grab. |
| Summon | `[LAYOUT]` `[M3-E]` FABs are prominent and reachable. Use component flexibility. | Offer one extended FAB, "Summon Hex", or a 48 dp portal dot. The portal grows to 120 dp. No hidden gesture-only summon. The system assist gesture may also open the panel. |
| Back and dismiss | `[MOBILE]` Follow Android behavior patterns, including predictive back. | Back closes the portal first, then the panel. Restore the previous focus. Do not trap the user in the portal. |
| Speech sync | `[M3-M]` `[A11Y]` Use effects springs for color and opacity. Do not rely on sound. | Edge brightness follows the voice amplitude. Run at most 2 effects at once. Captions are always available. TTS is off by default and reads aloud only when the user turns it on. |
| Label and type | `[A11Y]` `[M3-E]` Use sp, body text at 12 sp or larger, and 4.5:1 contrast. | The portal label uses an emphasized label style from the Material type scale. No text inside the cube. Two lines maximum. The label scales with the user's font size. |
| Playfulness | `[M3-E]` Expressive design creates emotional impact, but too many moments distract. | Three bands: 0 to 25 calm, 26 to 60 playful, 61 to 100 chaotic. One Calm switch sets 0. At most 3 quips per minute. Stop after 2 ignored quips. |
| Voice | `[A11Y]` Do not rely on sound. Provide captions and a mute control. | Use an original voice only. Lower the pitch by about 3 semitones. Add a light rasp and a short growl on punchlines. Do not clone an actor, a game character or a real person. Caption every line. Keep Mute visible. |
| Haptics | `[A11Y]` Haptics add a second channel of feedback. | One light tick on summon. A double tick on confirm. No haptic during roam. Respect the system haptic setting. |
| Reduced motion | `[A11Y]` Respect the system Remove animations setting. | Remove roam, rotation, morph and pulse. Use a cross-fade only. The portal opens and closes at once. All information stays available. |
| Performance | `[MOBILE]` Keep the app smooth and responsive. | Target 60 fps. Pause rendering when the screen is off, the app is in the background, or Battery Saver is on. No wake lock. One shader at a time. |
| Screen reader | `[A11Y]` Describe UI elements, set decorative items to null, and group related elements. | The tesseract is decorative, so its description is null. The portal button is named "Summon Hex". Announce the state. Focus order is portal, panel, close. |
| Error state | `[M3-E]` `[A11Y]` Use the error color role, a clear message and a recovery action. | Show an error ring, not a red flash. Show a text message and a Retry action. If screen consent or cloud is denied, fail closed and keep the text path. |

## 5. The Material portal

The portal is a transition, not a permanent new control. It borrows the FAB's reachable position
and the shape library's morph, and it uses the one hero-moment budget.

| Step | Visual | Motion | User control |
| :--- | :--- | :--- | :--- |
| 1. Rest | A 48 dp hexagon at the safe edge, or an extended FAB labelled "Summon Hex" | Effects spring on color only | Tap or the system assist gesture |
| 2. Invite | The hexagon opens into three tonal rings | Spatial spring, expressive scheme | Tap again to cancel |
| 3. Portal | A 120 dp aperture. The three rings are primary, secondary and tertiary | Shape morph, 300 ms to 500 ms visual target | Back cancels |
| 4. Reveal | Hex unfolds from the centre as a 96 dp tesseract | One slow rotation; no bounce into unsafe areas | Drag to move, tap to speak |
| 5. Settle | The panel opens with one primary action | Standard scheme for the panel | Type, speak or close |
| 6. Close | The rings fold back into the dot | Reverse morph | Back or tap outside |

The portal is the only place that uses the full three-ring animation. Settings, notifications and
the chat screen use standard Material motion. This keeps the hero moment rare.

## 6. Sacred numerology

This table is a memory aid, not a platform API and not a religious claim. The Source column says
whether a number comes from Material, Android, the repository or this spec.

| Number | Meaning for Hex | Source |
| ---: | :--- | :--- |
| 1 | One primary action per view | `[LAYOUT]` |
| 1 | One hero moment: the portal | `[M3-E]` |
| 2 | At most two hero moments in the whole product | `[M3-E]` |
| 3 | Three portal rings; three motion speeds; three playfulness bands; 3:1 non-text contrast | `[M3-M]` `[A11Y]` `[LOCAL]` |
| 4 | Four dimensions of the tesseract; four communication channels: form, color, motion, voice | `[LOCAL]` |
| 4.5 | 4.5:1 text contrast | `[A11Y]` |
| 7 | Seven M3 Expressive tactics: shape, color, type, containment, motion, flexibility, hero moments | `[M3-E]` |
| 8 | Eight cells in the tesseract; 8 dp spacing grid | `[LOCAL]` |
| 12 | Body text is at least 12 sp | `[A11Y]` |
| 16 | Sixteen vertices; 16 dp compact-screen margin | `[LOCAL]` |
| 32 | Thirty-two edges; no more than 32 visible edge segments at once | Geometry, `[LOCAL]` |
| 35 | The M3 Expressive shape library has 35 shapes | `[M3-E]` |
| 48 | Minimum touch target and the resting portal dot | `[A11Y]` `[LOCAL]` |
| 64 | Maximum assist tree depth | Code: `AssistNodes.MAX_DEPTH` |
| 96 | Minimum distance from a touch target during roam; the revealed tesseract size | `[LOCAL]` |
| 120 | Proposed maximum roam speed in dp/s for the chaotic band; the open portal size | `[LOCAL]` |
| 400 | Maximum assist tree nodes | Code: `AssistNodes.MAX_NODES` |
| 1500 | Assist wait in milliseconds | Code: `ASSIST_WAIT_MS` |

The last three numbers come from the assistant route, not from the character. They appear here
because the portal may open from the assist gesture. They are not visual sizes.

## 7. Voice and personality

Hex is sassy, metallic, growly and a little obnoxious. She is intrusive by design, but she never
traps the user. The tone is playful and sarcastic, never cruel. She does not comment on protected
traits, identity or personal data.

**Voice recipe.** Use an original synthetic voice. Lower the pitch by about 3 semitones. Add a
light metallic rasp. Add a short growl of 80 ms to 120 ms on a punchline. Keep the words clear. The
effect must not make speech harder to understand.

**No cloning.** Do not copy Penelope or Val from *Wreck-It Ralph*, Clank from *Borderlands*, or any
actor or real person. Use those performances only as a mood reference: sassy, metallic, playful.
The delivered voice must be an original design with its own name and its own samples.

**Annoyance budget.** At most 3 quips per minute. Stop after 2 ignored quips. Quiet hours and a
global Mute are always available. Never start a voice line before the user summons her. There is
no wake word and no always-on microphone.

**Captions.** Every spoken line has a caption in the panel. A user who cannot hear the voice gets
the same joke, warning or answer in text.

## 8. States

| State | Form | Motion | Voice | Haptic |
| :--- | :--- | :--- | :--- | :--- |
| Dormant | Hidden | None | None | None |
| Idle | 96 dp tesseract | Slow rotation, short roam | None | None |
| Roam | Tesseract on a spring path | 40 dp/s to 120 dp/s, rest 2 s to 6 s | None | None |
| Summon | Hexagon to portal to tesseract | Expressive spatial spring | Optional greeting, once | One light tick |
| Listen | Rounded square | Gentle pulse, no bounce | None | None |
| Think | Tesseract with one ring | Slow orbit, no text | None | None |
| Speak | Six-point star | Edge brightness follows voice | Original voice plus captions | None |
| Error | Tesseract with error ring | No flash | Short message plus caption | Double tick |
| Dismiss | Tesseract folds into the dot | Reverse morph | None | One light tick |

## 9. Acceptance criteria

1. The portal is the only full three-ring hero animation in the product.
2. Every portal action has a visible control and a 48 dp touch target.
3. Text contrast is at least 4.5:1. Non-text contrast is at least 3:1.
4. Body text is at least 12 sp and scales with the system font size.
5. No action is gesture-only. Back closes the portal, then the panel.
6. Remove animations stops roam, rotation, morph and pulse.
7. Screen reader focus order is portal, panel, close. The tesseract is decorative.
8. The voice is original. No actor or game character is cloned.
9. TTS is off by default. Mute and captions are always available.
10. The app does not start the microphone for Hex. The summon is a tap or the assist gesture.
11. Hex stays out of the keyboard, text fields, system bars and cutouts.
12. Rendering stops when the screen is off, the app is in the background, or Battery Saver is on.
13. The portal reaches 60 fps on the target phone. This is a test, not a claim.
14. A user can dismiss Hex in one action and turn her off in Settings.

## 10. Open decisions

- **One companion or two?** This spec treats Hex as the opt-in companion. If Hex replaces Val,
  keep Val's current switch and migrate its roam settings. If Hex is a second companion, only one
  may be visible at a time.
- **Voice engine.** Use the existing speech path and its privacy rules. Do not add a new engine for
  the first version.
- **Asset format.** Prefer a Compose-drawn tesseract or a vector asset. Do not ship a large video or
  a baked 4D render.
- **Portal host.** The existing overlay is the likely host. The panel can reuse the assistant panel
  pattern. This is a design choice for the implementation plan, not a code change here.

## 11. Not in scope

This document does not add app code, drawables, voice samples, a model, a new permission or a new
network call. It does not change the assistant route contract. It does not claim a Pixel 10 result.
The only product claim is the design rule and the test that will check it.

## 12. Sources

- [Start building with Material 3 Expressive](https://m3.material.io/blog/building-with-m3-expressive), Material Design, 2025-05-13.
- [Design for mobile](https://developer.android.com/design/ui/mobile), Android Developers.
- [Design for vision](https://developer.android.com/design/ui/mobile/guides/foundations/accessibility), Android Developers.
- [Layout basics](https://developer.android.com/design/ui/mobile/guides/layout-and-content/layout-basics), Android Developers.
- [Motion physics system](https://m3.material.io/styles/motion/overview), Material Design 3, 2025-05.
- `docs/avatar-roam.md` and `docs/VAL_OVERLAY.md`, the current roam and overlay rules.
- `core/src/main/kotlin/dev/lattice/edge/assist/AssistNodes.kt`, the 400-node and depth-64 caps.
- `app/src/main/kotlin/dev/lattice/edge/assist/HexCoreAssist.kt`, the 1500 ms assist wait.

A Component. 🙏
