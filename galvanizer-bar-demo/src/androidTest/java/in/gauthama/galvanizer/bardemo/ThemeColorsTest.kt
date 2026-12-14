package `in`.gauthama.galvanizer.bardemo

import android.app.Activity
import android.app.UiAutomation
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import `in`.gauthama.galvanizer.bar.CommandBarView
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Bar colours on three host themes (ThemeActivity): Material attributes light, Material attributes dark, and a dark
 * framework theme with no Material attributes. Colours are read from the bar's views; text needs 4.5:1 against its
 * background, the hint and the icons 3:1. Every failure is collected and reported together. Screenshots (collapsed,
 * panel with the hint, preview card) go to the demo's external files dir as theme_<name>_<step>.png.
 */
@RunWith(AndroidJUnit4::class)
class ThemeColorsTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ua: UiAutomation = inst.uiAutomation
    private val out = inst.targetContext.getExternalFilesDir(null)!!
    private val problems = mutableListOf<String>()

    private fun shot(name: String) = ua.takeScreenshot()?.let { File(out, "$name.png").outputStream().use { o -> it.compress(Bitmap.CompressFormat.PNG, 100, o) } }

    private fun lum(c: Int): Double {
        fun ch(v: Int) = (v / 255.0).let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
    }
    /** WCAG contrast; a translucent [fg] is first drawn over the opaque [bg]. */
    private fun contrast(fg: Int, bg: Int): Double {
        val a = Color.alpha(fg) / 255.0
        fun mix(f: Int, b: Int) = (f * a + b * (1 - a)).toInt()
        val f = Color.rgb(mix(Color.red(fg), Color.red(bg)), mix(Color.green(fg), Color.green(bg)), mix(Color.blue(fg), Color.blue(bg)))
        val l1 = lum(f); val l2 = lum(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
    private fun hex(c: Int) = String.format("#%08X", c)
    private fun check(theme: String, what: String, fg: Int, bg: Int, min: Double) {
        val r = contrast(fg, bg)
        println("THEME $theme $what ${hex(fg)} on ${hex(bg)} = ${"%.2f".format(r)} (min $min)")
        if (r < min) problems += "$theme: $what ${hex(fg)} on ${hex(bg)} = ${"%.2f".format(r)} < $min"
    }
    private fun expect(theme: String, what: String, ok: Boolean, detail: String) {
        println("THEME $theme $what: $detail ${if (ok) "ok" else "WRONG"}")
        if (!ok) problems += "$theme: $what: $detail"
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun bgOf(v: View): Int {
        var p: View? = v
        while (p != null) { (p.background as? GradientDrawable)?.color?.defaultColor?.let { return it }; p = p.parent as? View }
        error("no shape background above $v")
    }
    private fun resumed(theme: String): Activity {
        repeat(40) {
            var a: Activity? = null
            inst.runOnMainSync { a = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull() }
            a?.let { if (it is ThemeActivity && it.intent.getStringExtra("theme") == theme) return it }
            Thread.sleep(250)
        }
        error("ThemeActivity not resumed")
    }
    private fun attr(a: Activity, id: Int): Int {
        val tv = TypedValue(); a.theme.resolveAttribute(id, tv, true)
        return if (tv.resourceId != 0) a.getColor(tv.resourceId) else tv.data
    }

    private fun run(theme: String) {
        val ctx = inst.targetContext
        ctx.getSharedPreferences("galvanizer_bar", 0).edit().clear().commit()
        ua.executeShellCommand("am start -W -f 0x10008000 -n ${ctx.packageName}/${ThemeActivity::class.java.name} --es theme $theme").close()
        val a = resumed(theme); Thread.sleep(1200); shot("theme_${theme}_1_collapsed")
        lateinit var bar: CommandBarView
        inst.runOnMainSync { bar = a.findViewById(`in`.gauthama.galvanizer.bar.R.id.galvanizer_bar); bar.expand() }
        Thread.sleep(1200); shot("theme_${theme}_2_panel")
        val preview = "Water the fern today"
        inst.runOnMainSync { bar.showConfirm(preview, {}, {}) }
        Thread.sleep(1200); shot("theme_${theme}_3_card")

        inst.runOnMainSync {
            val views = all(bar)
            val toggle = bar.toggle
            val toggleBg = bgOf(toggle)
            // No tint: the icon keeps its drawable's own fill (bolt and close white, mic #5F6368).
            val toggleIcon = toggle.imageTintList?.defaultColor ?: Color.WHITE
            val input = bar.input as EditText
            val panelBg = bgOf(input)
            val mic = views.filterIsInstance<ImageButton>().first { it !== toggle }
            val micIcon = mic.imageTintList?.defaultColor ?: 0xFF5F6368.toInt()
            val texts = views.filterIsInstance<TextView>().filter { it !is Button && it !is EditText && it.isShown }
            val cardText = texts.first { it.text.toString() == preview }
            val title = texts.first { it.text.toString() == "Confirm" }
            val cardBg = bgOf(cardText)

            check(theme, "card text", cardText.currentTextColor, cardBg, 4.5)
            check(theme, "card title", title.currentTextColor, cardBg, 4.5)
            check(theme, "typed text", input.currentTextColor, panelBg, 4.5)
            check(theme, "hint", input.currentHintTextColor, panelBg, 3.0)
            check(theme, "toggle icon", toggleIcon, toggleBg, 3.0)
            check(theme, "mic icon", micIcon, panelBg, 3.0)
            // The bar follows the theme.
            when (theme) {
                "light" -> {
                    expect(theme, "panel = colorSurface", panelBg == 0xFFFFFBFE.toInt(), hex(panelBg))
                    expect(theme, "toggle = colorPrimary", toggleBg == 0xFF6750A4.toInt(), hex(toggleBg))
                }
                "dark" -> {
                    expect(theme, "panel = colorSurface", panelBg == 0xFF1C1B1F.toInt(), hex(panelBg))
                    expect(theme, "card = colorSurface", cardBg == 0xFF1C1B1F.toInt(), hex(cardBg))
                    expect(theme, "toggle = colorPrimary", toggleBg == 0xFFD0BCFF.toInt(), hex(toggleBg))
                    expect(theme, "toggle icon = colorOnPrimary", toggleIcon == 0xFF381E72.toInt(), hex(toggleIcon))
                }
                "plain" -> {
                    val back = attr(a, android.R.attr.colorBackground)
                    expect(theme, "panel = android:colorBackground", panelBg == back, "${hex(panelBg)} vs ${hex(back)}")
                    expect(theme, "card is dark", lum(cardBg) < 0.2, hex(cardBg))
                }
            }
            bar.clearCard()
        }
    }

    @Test fun barFollowsHostTheme() {
        for (t in listOf("light", "dark", "plain")) run(t)
        assertTrue("Contrast or theme problems:\n" + problems.joinToString("\n"), problems.isEmpty())
    }
}
