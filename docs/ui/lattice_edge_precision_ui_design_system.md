---
name: "Olympus — Lattice Edge"
description: "Olympus Foundry & Peak design system for Lattice Edge: warm basalt and marble surfaces, molten gold and tarnished gilt inlay frames, 45-degree chamfered corners (zero border-radius), and Marcellus SC + Archivo + Red Hat Mono typography."
---

## Overview

Olympus is the visual and architectural language of Lattice Edge: **The Peak and the Foundry**. It pairs classical carved-stone proportions with molten-metal precision. Surfaces step from warm basalt (`#0d0b0c`) through scaffold iron (`#1c181a`) and ash rock (`#382d2a`) in the Foundry (dark mode, default for Pixel 10), or sunlit marble (`#fdfbf5`) in the Peak (light mode).

- **Target Device & Viewport:** Pixel 10 (`390px` mobile width).
- **Theme Polarity:** Foundry (dark mode, default) with Peak (light mode) token parity. Never swap warm basalt `#0d0b0c` for a cool blue-black.
- **Do's:**
  - Use `0px` border-radius everywhere; corners take a 45° cut chamfer (`14px` on inlay frames, `8px` on buttons, keycaps, pills, and segmented controls).
  - Keep one primary `action` button per view (`molten` `#f6b73c` in Foundry, `gilt` `#fad058` in Peak, paired with `#0d0b0c` `on-action`). All other buttons use `ghost` styling with `1px` tarnished gilt (`#9c7d49`) borders.
  - Pair every status with its word, glyph, and color: `ok` (`✓`), `warn` (`!`), `crit` (`×`).
  - Use `Marcellus SC` (`>= 20px`) for panel titles and wordmarks, `Archivo` for UI body and tabular KPIs, and `Red Hat Mono` for eyebrows, labels, slot indices (`00–11`), macro tokens (`;dec–;thk`), and prompt IDs (`P-001–P-021`).
- **Don'ts:**
  - Never round corners (`rounded-full` or non-zero `border-radius` is forbidden).
  - Never stack two `action` buttons in the same view.
  - Never use cool blue-black `#10131A` or `#00A0E9` cyan; Olympus uses warm basalt, tarnished gilt, molten gold, and sky-ink (`#98a5b8`).
