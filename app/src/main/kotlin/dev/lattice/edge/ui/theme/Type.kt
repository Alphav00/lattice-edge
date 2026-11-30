package dev.lattice.edge.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.lattice.edge.R

// Bundled variable fonts from github.com/google/fonts (OFL; licenses in assets/licenses/).
// Both files' wght axis tops out at 800, so token weight "black" (900) renders at 800.

private fun family(res: Int) = FontFamily(
    listOf(400, 500, 600, 700, 900).map { w ->
        Font(
            res,
            weight = FontWeight(w),
            variationSettings = FontVariation.Settings(FontVariation.weight(minOf(w, 800))),
        )
    },
)

val PlusJakartaSans = family(R.font.plus_jakarta_sans)
val JetBrainsMono = family(R.font.jetbrains_mono)

object TokenSize { val xs = 11.sp; val sm = 13.sp; val base = 15.sp; val lg = 18.sp; val xl = 22.sp; val xxl = 28.sp }

private fun s(size: androidx.compose.ui.unit.TextUnit, w: FontWeight, f: FontFamily = PlusJakartaSans) =
    TextStyle(fontFamily = f, fontSize = size, fontWeight = w)

val LatticeTypography = Typography(
    displaySmall = s(TokenSize.xxl, FontWeight.Black),
    headlineSmall = s(TokenSize.xxl, FontWeight.Bold),
    titleLarge = s(TokenSize.xl, FontWeight.Bold),
    titleMedium = s(TokenSize.lg, FontWeight.SemiBold),
    titleSmall = s(TokenSize.base, FontWeight.SemiBold),
    bodyLarge = s(TokenSize.base, FontWeight.Normal),
    bodyMedium = s(TokenSize.base, FontWeight.Normal),
    bodySmall = s(TokenSize.sm, FontWeight.Normal),
    labelLarge = s(TokenSize.sm, FontWeight.SemiBold),
    labelMedium = s(TokenSize.xs, FontWeight.Medium),
    labelSmall = s(TokenSize.xs, FontWeight.Medium, JetBrainsMono),
)

/** Code / badge text. */
val CodeStyle = TextStyle(fontFamily = JetBrainsMono, fontSize = TokenSize.xs, fontWeight = FontWeight.Medium)
