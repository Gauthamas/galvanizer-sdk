package `in`.gauthama.galvanizer.bar

import android.content.Context
import android.graphics.Color
import androidx.core.graphics.ColorUtils

/**
 * The bar's colours, read once from the host activity's theme when the bar is built, so a light or dark app gets a
 * matching bar. Shapes, sizes and the card's buttons (the theme's own button style) are not affected.
 *
 * Each colour comes from the first source that has it:
 * 1. the Material attribute of that name in the app (colorSurface, colorOnSurface, colorPrimary, colorOnPrimary),
 *    looked up by name, so no Material library is needed;
 * 2. the framework attribute (android:colorBackground, android:textColorPrimary, android:textColorSecondary,
 *    android:colorAccent);
 * 3. the fixed colour the bar used before (white, black, #5F6368, #DADCE0, #1A73E8 and white).
 *
 * Contrast check: text on the card and panel needs 4.5:1 against them, the hint 3:1, the button's icon 3:1 against
 * the button. If the theme's colours fall short, that surface (or the button) uses the fixed colours instead, all of
 * them together, so theme and fixed colours are never mixed on one background.
 */
class BarColors internal constructor(
    /** Card and panel background. */
    val surface: Int,
    /** Card text and typed text. */
    val onSurface: Int,
    /** Card title, input hint and the mic icon. */
    val secondary: Int,
    /** Card and panel outline. */
    val outline: Int,
    /** The round button. */
    val accent: Int,
    /** The round button's icon. */
    val onAccent: Int,
    /** False: [surface], [onSurface], [secondary] and [outline] are the fixed colours. */
    val surfaceFromTheme: Boolean,
    /** False: [accent] and [onAccent] are the fixed colours. */
    val accentFromTheme: Boolean,
) {
    companion object {
        const val SURFACE = Color.WHITE
        const val ON_SURFACE = Color.BLACK
        const val SECONDARY = 0xFF5F6368.toInt()
        const val OUTLINE = 0xFFDADCE0.toInt()
        const val ACCENT = 0xFF1A73E8.toInt()
        const val ON_ACCENT = Color.WHITE
        const val TEXT_CONTRAST = 4.5
        const val HINT_CONTRAST = 3.0
        const val ICON_CONTRAST = 3.0

        /** Contrast ratio (1 to 21) of [fg] drawn over the opaque [bg]. */
        @JvmStatic
        fun contrast(fg: Int, bg: Int): Double = ColorUtils.calculateContrast(ColorUtils.compositeColors(fg, bg), bg)

        internal fun read(context: Context): BarColors {
            fun named(name: String) = context.resources.getIdentifier(name, "attr", context.packageName)
            fun color(attr: Int): Int? {
                if (attr == 0) return null
                val a = context.obtainStyledAttributes(intArrayOf(attr))
                return try { if (a.hasValue(0)) a.getColorStateList(0)?.defaultColor else null } catch (_: RuntimeException) { null } finally { a.recycle() }
            }
            fun opaque(c: Int?) = c?.takeIf { Color.alpha(it) == 255 }

            // Surface: background, main text, secondary text (title, hint, mic).
            val surface = opaque(color(named("colorSurface"))) ?: opaque(color(android.R.attr.colorBackground))
            val onSurface = color(named("colorOnSurface")) ?: color(android.R.attr.textColorPrimary)
            val secondary = color(android.R.attr.textColorSecondary)
            val surfaceOk = surface != null && onSurface != null && secondary != null &&
                contrast(onSurface, surface) >= TEXT_CONTRAST &&
                contrast(secondary, surface) >= TEXT_CONTRAST // the title is text; the hint (same colour) needs 3
            // Button: fill and icon. The framework has no "on accent" colour: white, as before.
            val accent = opaque(color(named("colorPrimary"))) ?: opaque(color(android.R.attr.colorAccent))
            val onAccent = color(named("colorOnPrimary")) ?: ON_ACCENT
            val accentOk = accent != null && contrast(onAccent, accent) >= ICON_CONTRAST

            return BarColors(
                surface = if (surfaceOk) surface!! else SURFACE,
                onSurface = if (surfaceOk) ColorUtils.compositeColors(onSurface!!, surface!!) else ON_SURFACE,
                secondary = if (surfaceOk) ColorUtils.compositeColors(secondary!!, surface!!) else SECONDARY,
                outline = if (surfaceOk) ColorUtils.blendARGB(surface!!, ColorUtils.compositeColors(onSurface!!, surface), 0.12f) else OUTLINE,
                accent = if (accentOk) accent!! else ACCENT,
                onAccent = if (accentOk) ColorUtils.compositeColors(onAccent, accent!!) else ON_ACCENT,
                surfaceFromTheme = surfaceOk, accentFromTheme = accentOk,
            )
        }
    }

    override fun toString() = "BarColors(surface=%08X onSurface=%08X secondary=%08X outline=%08X accent=%08X onAccent=%08X theme=%b/%b)"
        .format(surface, onSurface, secondary, outline, accent, onAccent, surfaceFromTheme, accentFromTheme)
}
