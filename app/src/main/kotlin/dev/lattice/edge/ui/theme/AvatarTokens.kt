package dev.lattice.edge.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * HexCore and launcher colours. These values mirror the `hex` group in `docs/design-tokens.json`
 * (`components.hex`). AvatarViews, TesseractAvatar and MotifMarks read them here, not from
 * private colour values. Excludes rejected Stitch / PR #277 palettes.
 */
object HexCoreTokens {
    val deepGunmetal: Color = AeroPalette.deepGunmetal // #0B111A
    val gunmetal: Color = AeroPalette.panelBottom      // #111927
    val cyan: Color = AeroPalette.aqua                 // #38BDF8
    val violet: Color = AeroPalette.violet             // #C084FC
    val ice: Color = AeroPalette.ice                   // #E0F2FE
    val launcherGold: Color = Color(0xFFE7B54A)        // #E7B54A
}

/**
 * Legacy candy ORB palette (`AvatarMode.ORB`). It lives in the theme so AvatarViews has no
 * private colour values. It is not part of the HexCore palette or the `hex` token group.
 */
object OrbPalette {
    val grape: Color = Color(0xFF7C5CFF)
    val pink: Color = Color(0xFFFF5C9E)
    val mint: Color = Color(0xFF19C37D)
    val ink: Color = Color(0xFF1D1430)
}
