# Avatar atlas layout (v1)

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
