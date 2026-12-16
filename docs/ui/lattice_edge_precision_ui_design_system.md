---
name: "Tactile Instrument + HellScape + Cold Occult — Lattice Edge"
description: "Lattice Edge design systems: Tactile Instrument (slate/paper surfaces, cobalt primary, signal accents, 6/10/14/20 px rounded geometry), HellScape (charred cinder, ember primary, sulfur, bile, wraith, blood, jagged cut corners and ember edges) and Cold Occult (cold blue-black console shell, hairline gradient panels, ember only on active signals and the primary action)."
---

## Overview

Lattice Edge uses the **Tactile Instrument** design system, with **HellScape** as its full infernal dark theme and **Cold Occult** as its cold blue-black console dark theme. [`docs/design-tokens.json`](../design-tokens.json) (lattice-instrument v1.2.0) holds the tokens, and the Android theme applies them in `app/src/main/kotlin/dev/lattice/edge/ui/theme/`: `Color.kt` (colour schemes and signal colours), `Shape.kt` (spacing and radii), `Hellscape.kt` (HellScape palette, cut shapes and ember effects), `ColdOccult.kt` (Cold Occult shapes, panels, chrome, wells, scene and slider), and `Type.kt` (fonts and the type scale).

- **Theme modes:** Instrument Dark (default) uses slate surfaces. Instrument Light uses paper surfaces and has the same 27 semantic token names. HellScape is a dark-only mode with its own 27 semantic tokens in `semantic.hellscape`. Cold Occult is a dark-only mode with its own 27 semantic tokens in `semantic.cold-occult`. All are selectable in Settings > System > Theme. Aero 2000 is a separate dark-only theme in `Color.kt` (`AeroColors`, `AeroPalette`) and is not in the token file.
- **Target device:** Pixel 10 (`390px` mobile width reference).
- **Use semantic tokens:** Read colours through `MaterialTheme.colorScheme` and `LocalInstrumentColors.current`. Do not hard-code hex values in screens.
- **Android bindings:** `codeSyntax.ANDROID` in the token file names the real theme symbol: `InstrumentDarkColors.<slot>`, `InstrumentLightColors.<slot>`, `HellscapeColors.<slot>`, `ColdOccultColors.<slot>`, `InstrumentDarkExtended.<signal>`, `InstrumentLightExtended.<signal>`, `HellscapeExtended.<signal>`, `ColdOccultExtended.<signal>`, or `ColdOccultPalette.<name>`.

## Colours

`docs/design-tokens.json` defines 70 colour primitives and 27 semantic aliases for each of the dark, light, hellscape and cold-occult modes. `Color.kt` sets the same values in `InstrumentDarkColors`, `InstrumentLightColors`, `HellscapeColors`, and `ColdOccultColors` (with `ColdOccultPalette` as the single Kotlin home for the Cold Occult primitives).

### Semantic colours

| Token | Instrument Dark | Instrument Light | HellScape |
| --- | --- | --- | --- |
| `surface` | `#0F1115` | `#F7F8FA` | `#120A0B` |
| `surface-dim` | `#090B0E` | `#E8ECF2` | `#0B0506` |
| `surface-bright` | `#232833` | `#FFFFFF` | `#2E1819` |
| `surface-container-lowest` | `#090B0E` | `#FFFFFF` | `#0B0506` |
| `surface-container-low` | `#15181E` | `#F0F2F6` | `#1A0E0F` |
| `surface-container` | `#1B1F27` | `#E8ECF2` | `#241314` |
| `surface-container-high` | `#232833` | `#DFE4EC` | `#2E1819` |
| `surface-container-highest` | `#2C3240` | `#D3DAE5` | `#3A1E1F` |
| `on-surface` | `#EEF1F6` | `#11141A` | `#F7EDE8` |
| `on-surface-variant` | `#A7B0C0` | `#4A5363` | `#D2BDB6` |
| `outline` | `#626F86` | `#737D8F` | `#8C6A63` |
| `outline-variant` | `#2B313D` | `#C5CCD8` | `#4A2627` |
| `primary` | `#5EA2FF` | `#0B57D0` | `#FF6B3D` |
| `on-primary` | `#07162E` | `#FFFFFF` | `#1A0806` |
| `primary-container` | `#17325C` | `#D6E4FF` | `#3D1208` |
| `on-primary-container` | `#D6E4FF` | `#07162E` | `#FFD9C9` |
| `secondary` | `#34D399` | `#065F46` | `#A3E635` |
| `on-secondary` | `#07162E` | `#FFFFFF` | `#1A0806` |
| `tertiary` | `#38BDF8` | `#0369A1` | `#93C5FD` |
| `on-tertiary` | `#07162E` | `#FFFFFF` | `#1A0806` |
| `error` | `#FB7185` | `#BE123C` | `#FF5C5C` |
| `on-error` | `#07162E` | `#FFFFFF` | `#1A0806` |
| `signal-local` | `#34D399` | `#065F46` | `#A3E635` |
| `signal-remote` | `#38BDF8` | `#0369A1` | `#93C5FD` |
| `signal-caution` | `#FBBF24` | `#92400E` | `#FFC857` |
| `signal-fault` | `#FB7185` | `#BE123C` | `#FF5C5C` |
| `code-background` | `#090B0E` | `#FFFFFF` | `#0B0506` |

### Primitive palette

- **Slate (Instrument dark):** `slate-980` `#090B0E`, `slate-950` `#0F1115`, `slate-900` `#15181E`, `slate-850` `#1B1F27`, `slate-800` `#232833`, `slate-750` `#2C3240`, `slate-700` `#2B313D`, `slate-500` `#626F86`, `slate-300` `#A7B0C0`, `slate-50` `#EEF1F6`.
- **Paper (Instrument light):** `paper-0` `#FFFFFF`, `paper-50` `#F7F8FA`, `paper-100` `#F0F2F6`, `paper-150` `#E8ECF2`, `paper-200` `#DFE4EC`, `paper-250` `#D3DAE5`, `paper-350` `#C5CCD8`.
- **Ink (Instrument light):** `ink-500` `#737D8F`, `ink-700` `#4A5363`, `ink-950` `#11141A`.
- **Instrument accents:** cobalt `cobalt-100` `#D6E4FF`, `cobalt-400` `#5EA2FF`, `cobalt-700` `#0B57D0`, `cobalt-900` `#17325C`, `cobalt-950` `#07162E`; signals emerald `emerald-400` `#34D399` and `emerald-800` `#065F46`; sky `sky-400` `#38BDF8` and `sky-700` `#0369A1`; amber `amber-400` `#FBBF24` and `amber-800` `#92400E`; rose `rose-400` `#FB7185` and `rose-700` `#BE123C`.
- **HellScape cinder and ash:** `cinder-975` `#0B0506`, `cinder-950` `#120A0B`, `cinder-900` `#1A0E0F`, `cinder-850` `#241314`, `cinder-800` `#2E1819`, `cinder-750` `#3A1E1F`, `cinder-700` `#4A2627`, `ash-600` `#8C6A63`, `ash-300` `#D2BDB6`, `ash-50` `#F7EDE8`.
- **HellScape fire and signals:** `ember-500` `#FF6B3D`, `ember-950` `#3D1208`, `ember-100` `#FFD9C9`, `hell-ink` `#1A0806`, `sulfur-400` `#FFC857`, `bile-400` `#A3E635`, `wraith-400` `#93C5FD`, `blood-500` `#FF5C5C`.

## Dimensions

`Shape.kt` holds the Instrument spacing and radius values in `InstrumentSpacing` and `InstrumentShapes`; `Type.kt` holds the font sizes. They match `primitives.dimension` in the token file.

| Token | Value | Android |
| --- | --- | --- |
| `space-xs` | `4px` | `InstrumentSpacing.xs` |
| `space-sm` | `8px` | `InstrumentSpacing.sm` |
| `space-md` | `12px` | `InstrumentSpacing.md` |
| `space-lg` | `16px` | `InstrumentSpacing.lg` |
| `space-xl` | `24px` | `InstrumentSpacing.xl` |
| `space-xxl` | `32px` | `InstrumentSpacing.xxl` |
| `ime-grid-gap` | `6px` | `InstrumentSpacing.imeGridGap` |
| `touch-min` | `48px` | `InstrumentSpacing.minTouchTarget` |
| `radius-xs` | `6px` | `InstrumentShapes.extraSmall` |
| `radius-sm` | `10px` | `InstrumentShapes.small` |
| `radius-md` | `14px` | `InstrumentShapes.medium` |
| `radius-lg` | `20px` | `InstrumentShapes.large` |
| `radius-full` | `9999px` | `CircleShape` |
| `font-size-headline` | `24px` | `InstrumentTypography.headlineMedium` |
| `font-size-title` | `16px` | `InstrumentTypography.titleMedium` |
| `font-size-body` | `14px` | `InstrumentTypography.bodyMedium` |
| `font-size-code` | `12px` | `CodeStyle` |
| `font-size-label-sm` | `11px` | `InstrumentTypography.labelSmall` |

`InstrumentShapes.extraLarge` also sets `20px`, the same as `large`. `radius-full` uses Compose `CircleShape` for pills and circles.

While HellScape is on, `LatticeEdgeTheme` uses `HellscapeShapes` in `Hellscape.kt` instead of `InstrumentShapes`. HellScape cuts opposite corners and leaves a hairline cut on the other two: chips `5/1/5/1px`, tiles `9/2/9/2px`, medium controls `12/2/12/2px`, panels `16/3/16/3px`, large sheets `20/4/20/4px`. Spacing and type sizes stay the same in every theme.

## Typography

`Type.kt` bundles two variable fonts from `res/font` and binds them to `InstrumentTypography` and `CodeStyle`. All themes share them.

- **Sans:** `sans` = `["Plus Jakarta Sans", "sans-serif"]` maps to `InstrumentSans` (`plus_jakarta_sans.ttf`). UI body and tabular KPIs use it.
- **Mono:** `mono` = `["JetBrains Mono", "monospace"]` maps to `InstrumentMono` (`jetbrains_mono.ttf`). `CodeStyle` uses it with tabular numerals for code and telemetry.
- **Weights:** `regular` `400` (`FontWeight.Normal`), `medium` `500` (`FontWeight.Medium`), `semibold` `600` (`FontWeight.SemiBold`), `bold` `700` (`FontWeight.Bold`).
- **Type scale:** `InstrumentTypography` fills all 15 Material 3 slots. Display styles in `Type.kt` use `FontWeight.Black` (900); the bundled variable fonts cap weight at 800.

## HellScape

HellScape is a complete dark theme, not a palette swap. Its app symbols are `HellscapeColors` and `HellscapeExtended` in `Color.kt`, and `HellscapeShapes`, `HellscapePalette`, and the effects in `Hellscape.kt`.

- **Palette:** charred cinder surfaces, bone ink, molten ember primary (`#FF6B3D`), sulfur caution (`#FFC857`), bile local signal (`#A3E635`), wraith remote signal (`#93C5FD`), and blood fault (`#FF5C5C`). Every text pair meets WCAG 2.2 AA on its surface.
- **Panels:** charred vertical gradient, hairline cut borders, a 3px burning strip (sulfur, ember, blood) down the left edge with a soft bloom, and a heat sheen that drifts on the shared frame clock. Titled panels take a hotter head bar with ember monospace caps.
- **Tiles, chips and dock:** scorched metal gradient with an ember highlight along the top and a dark bottom line; selected controls use the deep ember gradient with a bright left edge. The dock uses full-width cinder window chrome and the selected tab takes the cut tile shape.
- **Frame:** radial ember scene wash from the top centre, the infernal tesseract drifting behind the content, plus ember edge glimmers on the screen top and dock top that drift on the shared clock (static under reduced motion).
- **Chat and core:** user and assistant bubbles, the composer, and the telemetry strip use charred glass cards with a hot ember-to-sulfur edge; the Hub stage rings, core sphere and wire globe use ember, sulfur, and blood; the docked voice ring runs ember to sulfur; the telemetry scope trace runs ember, sulfur, and bile; Decide winner bars take an ember-sulfur sheen.
- **System surfaces:** the keyboard window background is `#120A0B`; the home-screen widget uses `#241314`, `#F7EDE8`, bile (`#A3E635`) for live, and sulfur (`#FFC857`) for standby; Settings lists HellScape as a theme choice.
- **Motion:** HellScape shares the frame drift clock; all movement stops under reduced motion. Panels and glass cards invalidate only their own layers.

## Legacy files

`overlay_c_gate_hard_stop_olympus.html` in this folder is an earlier static mockup. It still uses the retired Olympus palette and is not a reference for current colours.

## Cold Occult

Cold Occult is a complete dark-only theme, not a screen-by-screen reskin. Its app symbols are `ColdOccultColors` and `ColdOccultExtended` in `Color.kt`, `ColdOccultShapes`, `ColdOccultPalette` and the shared effects in `ColdOccult.kt`, and `ThemeMode.COLD_OCCULT`. It is selectable in Settings > System > Theme alongside System, Dark, Light, Aero and HellScape.

- **Palette:** backgrounds `#07090E`/`#0A0C10`; panel gradient `#0E1523` to `#0B1019`; raised field/chip `#151C2A`; decorative hairline `#1E293B`; 3:1 control outline `#64748B`; frost/mist text `#E2E8F0`/`#94A3B8`; active/primary ember `#F97316` with `#DB371F` action edge; gold `#FBBF24`/`#FDE68A`; selected chip fill `#451628`; secondary neon `#EC4899`; local `#10B981`, remote `#38BDF8`, caution `#F59E0B`, fault `#FB7185`. Every value comes from the `cold-occult` semantic mode in `docs/design-tokens.json`; screens have no Cold Occult colour literals.
- **Surfaces and controls:** 1dp hairline panels with the vertical gradient and panel-header divider; 2/4/6/8dp radii and small cut-corner tiles; uppercase 11-12sp JetBrains Mono labels with +0.08-0.12em tracking and right-aligned tabular values; dark raised unselected chips; deep-wine selected chips with pale-gold text and ember edge; 4dp slider track with 2dp ember fill and 10dp square handle; 6-8dp status dots. Glow is reserved for the HexCore core/sigil and the primary action.
- **System surfaces:** the IME window background is `#0A0C10`; the home-screen widget uses `#0E1523`, `#E2E8F0`, local `#10B981` for on and caution `#F59E0B` for standby. The Prism glimmer, Aero scene and infernal tesseract are disabled while Cold Occult is active.
- **Contrast:** `ColdOccultThemeTest` checks body text and selected/primary ink at >= 4.5:1 and control outlines/edges at >= 3:1.
