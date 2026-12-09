# Avatar atlas layout (v1 and v2)

The overlay avatar can show any sprite sheet. A layout file says where each pose's frames sit.

## What the app accepts

- **Sheet:** a PNG, JPEG or WebP, at most 8 MB and 8.4 million pixels (for example 4096 x 2048). It is imported on the phone (Status, Val everywhere, Import sprite) and never committed to this repo.
- **Layout:** a `.json` file that follows [avatar-atlas.v1.schema.json](avatar-atlas.v1.schema.json), at most 64 KB (Import layout). Its `image` size must match the sheet exactly.
- A 1152 x 2304 Candy Cockpit sheet needs no layout file. [candy-cockpit.layout.json](candy-cockpit.layout.json) is the built-in layout written out, and a test checks that the two are the same.

## The model

- The sheet is a grid of `cell` sized frames. Cell `[0, 0]` starts at `origin`, and `gutter` is the space between cells (divider lines, padding).
- `poses` lists frames as `[column, row]` in play order. Cells can be shared between poses, so a sheet does not need one row per pose. Only `idle` is required; any pose left out plays the idle frames at the idle speed.
- `fps` is optional per pose; without it the pose keeps its built-in speed.
- `portrait` is the square crop, in cell coordinates, shown in the round bubble.

## Problems the schema fixes

| Sheet | Before | With a layout |
|---|---|---|
| 1152 x 2304 candy sheet, 8 pose rows, 2 to 6 frames each | Worked | Unchanged; no layout needed |
| 4096 x 1024 single-row strip of 6 frames | Refused: not PNG, not 1152 x 2304, one row instead of eight, 682.67 px pitch with 4 px divider lines | [strip-6.layout.json](strip-6.layout.json): 676 px cells, origin x 2, gutter 7, poses mapped to the six expressions |

Background colour is part of the sheet. The bubble crop shows whatever is behind the character, so an opaque background (candy sprinkles, a desktop scene) shows inside the circle.

## Checks

`AtlasLayout.parse` in `:core` refuses, naming the field: a wrong `schema`, unknown fields or poses, missing `idle`, non-integer numbers, a portrait that does not fit in one cell, a frame outside the sheet, more than 32 frames for a pose, and a sheet over the pixel cap. The overlay only decodes a sheet when a layout fits its exact size.

## Version 2 (timing)

[avatar-atlas.v2.schema.json](avatar-atlas.v2.schema.json) adds optional timing fields. Every version 1 file keeps working unchanged, and changing its `schema` value to `lattice-edge/avatar-atlas@2` gives the same playback. A file that says `@1` and uses a new field is refused, naming the field. [strip-6.v2.layout.json](strip-6.v2.layout.json) is an example.

| Field | Where | Meaning |
|---|---|---|
| `durationsMs` | pose | One value per frame, 16 to 2000 ms. Overrides `fps`. |
| `loopMode` | pose | `loop` (default), `pingPong` (0 1 2 1 0) or `once` (holds the last frame). |
| `easing` | pose | `linear` (default), `standard` or `decelerate`. Shapes the cycle phase `u` only; frame timing stays linear. |
| `substeps` | pose | 0 to 4 blend steps between two frames. Keep 0 for pixel art: blending two cells ghosts the frames. |
| `crossfadeMs` | top level or pose | 0 to 400 ms fade-out of the previous pose. 0 (default) is a hard cut. |
| `source` | top level | Optional `generator` (plain text) and `sha256` (64 hex characters of the sheet). Never a prompt or a link. |

Version 2 allows 64 frames per pose (version 1: 32). The sheet size cap is unchanged. The overlay does not draw crossfades or blends yet; that comes with the UI slice.
