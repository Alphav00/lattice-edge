# Design tokens schema

`docs/design-tokens.schema.json` is a JSON Schema (Draft 2020-12) that defines the allowed shape of `docs/design-tokens.json`. It is a closed-world schema: objects with fixed fields, such as the root, token objects, and extensions, reject extra keys. The schema `$id` is `https://schemas.pathofphi.com/design-tokens.v1.schema.json` and its `title` is `ConstrainedFigmaDesignTokens`.

## Root fields

The token file must have these five fields and no others:

| Field | Content |
| --- | --- |
| `$schema` | URI string. The token file sets it to the schema `$id`. |
| `$metadata` | Object with four fields: `name` (string, 2 to 96 characters), `version` (`major.minor.patch`), `dtcgVersion` (must be `2025.10`), and `figmaCollectionOrder` (must be exactly `["primitives", "semantic", "components"]`). Extra fields are not allowed. |
| `primitives` | Object with six required groups: `color`, `dimension`, `fontFamily`, `fontWeight`, `duration`, and `cubicBezier`. Each group is a non-empty object. Each key in a group is a token name. Each value follows the matching token type below. |
| `semantic` | Object with three required fields: `light`, `dark`, and `hellscape`. Each is a non-empty object of alias tokens. |
| `components` | Object whose keys are component names. Each component is a non-empty object of alias tokens. |

## Token types

Every token has `$type` and `$value`. `$description` is an optional string, except on color primitives, where it is required and must be at least 8 characters long. Token objects reject keys not listed here.

### Shared `com.figma` extension

Color, dimension, fontFamily, fontWeight, and alias tokens require `$extensions` with a `com.figma` object. Color tokens also require `com.pantone`. Duration and cubicBezier tokens do not allow `$extensions`.

The `com.figma` object has three fields and no others:

- `hiddenFromPublishing`: boolean.
- `scopes`: non-empty array of unique strings. Allowed values: `ALL_SCOPES`, `TEXT_FILL`, `FRAME_FILL`, `SHAPE_FILL`, `STROKE_COLOR`, `CORNER_RADIUS`, `GAP`, `WIDTH_HEIGHT`, `FONT_FAMILY`, `FONT_SIZE`, `FONT_WEIGHT`, `LINE_HEIGHT`, `OPACITY`, `EFFECT_COLOR`.
- `codeSyntax`: object. `WEB` is required and must have the form `var(--ds-name)` (lowercase letters, digits, and hyphens). `ANDROID` and `iOS` are optional strings, each at least 2 characters long.

### Color primitive

- `$type`: `"color"`.
- `$value`: hex color, `#RRGGBB` or `#RRGGBBAA`.
- `$description`: required, at least 8 characters.
- `$extensions`: required; holds exactly `com.pantone` and `com.figma`.
- `com.pantone`: object with `coated`, `uncoated`, and `oklch`. A Pantone code starts with `PMS` and ends with `C` (coated) or `U` (uncoated). The middle is a number of 3 to 4 digits, `Cool Gray` or `Warm Gray` with 1 to 2 digits, `Black`, `Black` with 1 to 2 digits, or `White`. The `oklch` value looks like `oklch(17.5% 0.008 260)`.
- `com.figma`: see the shared extension above.

### Dimension

- `$type`: `"dimension"`.
- `$value`: number with `px` or `rem`, for example `4px` or `1.5rem`. It needs a digit before the decimal point.
- `$extensions.com.figma`: required.

### Font family

- `$type`: `"fontFamily"`.
- `$value`: non-empty array of non-empty strings, for example `["Plus Jakarta Sans", "sans-serif"]`.
- `$extensions.com.figma`: required.

### Font weight

- `$type`: `"fontWeight"`.
- `$value`: integer, one of `400`, `500`, `600`, or `700`.
- `$extensions.com.figma`: required.

### Duration

- `$type`: `"duration"`.
- `$value`: whole number of milliseconds with the suffix `ms`, for example `150ms`.
- No `$extensions`.

### Cubic bezier

- `$type`: `"cubicBezier"`.
- `$value`: array of exactly 4 numbers. Each number is from 0.0 to 1.0.
- No `$extensions`.

### Alias token

Alias tokens are used in `semantic` and `components` only.

- `$type`: one of `"color"`, `"dimension"`, `"fontFamily"`, or `"fontWeight"`.
- `$value`: alias in braces, for example `{primitives.color.slate-950}` or `{semantic.dark.surface-container-high}`. The alias starts with a lowercase letter and uses 3 to 96 lowercase letters, digits, underscores, dots, or hyphens.
- `$extensions.com.figma`: required.

The schema checks only the alias format. It does not check that the target token exists.

## CI check

The `build` job in `.github/workflows/android.yml` runs on pull requests and on pushes to `main`. Its first step, "Validate design tokens and keyboard layout against JSON Schema", checks the token file:

1. It installs `jsonschema==4.26.0` with Python 3.
2. It loads `docs/design-tokens.schema.json` and `docs/design-tokens.json`.
3. It validates the token file with `jsonschema.Draft202012Validator`.
4. In the same step, it validates `docs/keyboard-layout.json` against `docs/keyboard.schema.json`.
5. For each error, it prints `[TOKEN_VALIDATION_ERROR] <json_path>: <message>`.
6. It exits with code 1 when there is any error, so the step and the workflow fail.

This step runs before Java and Gradle setup. A bad token file fails the run before the Android build starts.
