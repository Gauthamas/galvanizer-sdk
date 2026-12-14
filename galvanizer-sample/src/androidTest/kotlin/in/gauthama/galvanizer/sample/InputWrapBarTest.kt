package `in`.gauthama.galvanizer.sample

import android.graphics.Bitmap
import android.graphics.Rect
import android.text.InputType
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.gauthama.galvanizer.android.GalvanizerBar
import `in`.gauthama.galvanizer.core.ActionSpec
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.Mapper
import `in`.gauthama.galvanizer.core.galvanizer
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

/**
 * The input with a long command (GalvanizerBar on the device): it wraps from one line to two, then scrolls inside the
 * field with the cursor in view; the first words of a two-line command stay readable; the keyboard keeps Send; the
 * hints stay one line; the card's buttons stay on screen above the keyboard. Run it at each font scale and width to
 * check (instrumentation argument "label" names the screenshots, saved in the app's files/shots). Checks are logged
 * (tag GalvWrap) and asserted at the end.
 */
@RunWith(AndroidJUnit4::class)
class InputWrapBarTest {
    private lateinit var sc: ActivityScenario<PlantsActivity>
    private val fails = ArrayList<String>()
    private val label = InstrumentationRegistry.getArguments().getString("label") ?: "default"
    /** Commands of growing length: the longest that wraps to exactly two lines here is the two-line case. */
    private val candidates = listOf("water the big fern", "add a rose to my list", "water the big fern now", "add a plant called the big fern", "add a task pay the bill in the work category",
        "add a task call the dentist tomorrow at 10 am", "add a task call the dentist tomorrow at 10 am in the personal category")
    private val long = "add a task send the report tomorrow at 9 am in the work category, repeat every week and remind me twice"
    private val registry = galvanizer {
        screens("main")
        action("add_plant", "Add a plant") { text("name"); examples("add a rose", "remove the basil plant from the list on the kitchen window sill"); handler {} }
    }
    private val mapper = object : Mapper {
        override fun map(sentence: String, actions: List<ActionSpec>, today: LocalDate): MapResult =
            if (sentence == "add a plant") MapResult.Call("add_plant", emptyMap()) else MapResult.None
    }

    private fun <T> ui(f: (PlantsActivity) -> T): T { var r: Any? = null; sc.onActivity { r = f(it) }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun check(step: String, got: Any?, ok: Boolean) {
        val line = "| $label | $step | $got | ${if (ok) "pass" else "FAIL"} |"
        Log.i("GalvWrap", line); if (!ok) fails += line
    }
    private fun until(ms: Long = 5000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(50) }
        return cond()
    }
    private fun idle() = InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    private fun shot(name: String) {
        idle(); Thread.sleep(400)
        val b = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "shots").apply { mkdirs() }
        File(dir, "${label}_$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @After fun close() { if (::sc.isInitialized) sc.close() }

    /** The field's state: lines, visible lines, whether the first and the cursor's line are in view. */
    private data class Field(val lines: Int, val height: Int, val firstVisible: Boolean, val cursorVisible: Boolean, val canScrollUp: Boolean, val text: String)
    private fun field(h: GalvanizerBar.Handle): Field = ui { _ ->
        val e = h.bar.input
        val l = e.layout
        val top = e.scrollY; val bottom = e.scrollY + e.height - e.totalPaddingTop - e.totalPaddingBottom
        val first = l == null || l.getLineTop(0) >= top
        val cl = l?.getLineForOffset(maxOf(0, e.selectionEnd)) ?: 0
        val cursor = l == null || (l.getLineTop(cl) >= top && l.getLineBottom(cl) <= bottom + 1)
        Field(e.lineCount, e.height, first, cursor, e.canScrollVertically(-1), e.text.toString())
    }
    private fun type(h: GalvanizerBar.Handle, s: String) {
        ui { h.bar.input.setText("") }; idle()
        InstrumentationRegistry.getInstrumentation().sendStringSync(s); idle(); Thread.sleep(200)
    }
    private fun imeTop(): Int? = ui { a ->
        val i = ViewCompat.getRootWindowInsets(a.window.decorView) ?: return@ui null
        if (!i.isVisible(WindowInsetsCompat.Type.ime())) null else a.window.decorView.height - i.getInsets(WindowInsetsCompat.Type.ime()).bottom
    }
    private fun buttons(v: View): List<Button> = if (v is Button) listOf(v) else if (v is ViewGroup) (0 until v.childCount).flatMap { buttons(v.getChildAt(it)) } else emptyList()
    /** Each visible button: fully shown on screen and above the keyboard. */
    private fun buttonsOnScreen(h: GalvanizerBar.Handle, labels: List<String>, limit: Int?): Map<String, Boolean> = ui { _ ->
        val shown = buttons(h.bar).filter { it.isShown && it.text.toString() in labels }
        labels.associateWith { t ->
            val b = shown.firstOrNull { it.text.toString() == t } ?: return@associateWith false
            val r = Rect(); val loc = IntArray(2); b.getLocationOnScreen(loc)
            val full = b.getGlobalVisibleRect(r) && r.height() == b.height
            full && (limit == null || loc[1] + b.height <= limit)
        }
    }

    @Test fun longCommandsAreReadable() {
        sc = ActivityScenario.launch(PlantsActivity::class.java)
        val h = ui { a -> GalvanizerBar.attach(a, registry, mapper) { "main" } }
        ui { h.bar.expand() }
        check("keyboard shown", imeTop(), until(10_000) { imeTop() != null })
        val conf = ui { a -> a.resources.configuration.let { "font ${it.fontScale}, ${it.screenWidthDp} dp wide" } }
        check("configuration", conf, true)

        // the keyboard keeps Send: plain text, no new line
        val (type, action) = ui { h.bar.input.inputType to (h.bar.input.imeOptions and EditorInfo.IME_MASK_ACTION) }
        check("input type has no new line; action Send", "type=$type action=$action",
            type and InputType.TYPE_TEXT_FLAG_MULTI_LINE == 0 && action == EditorInfo.IME_ACTION_SEND)

        // empty: one line, the rotating hint as before
        val empty = field(h)
        check("empty: one line", empty, empty.lines == 1)
        shot("1_empty_hint")

        // a short command stays one line
        type(h, "add a rose")
        val short = field(h)
        check("short: one line, same height as empty", short, short.lines == 1 && short.height == empty.height)

        // each command: up to two lines all shown from the first word; longer, two lines high with the cursor in view
        val seen = LinkedHashMap<String, Field>()
        for (s in candidates) {
            type(h, s)
            val f = field(h); seen[s] = f
            when {
                f.lines == 1 -> check("\"$s\": one line", f, f.firstVisible && f.cursorVisible && f.height == empty.height && f.text == s)
                f.lines == 2 -> check("\"$s\": two lines, first words and cursor visible, taller", f,
                    f.firstVisible && f.cursorVisible && !f.canScrollUp && f.height > empty.height && f.text == s)
                else -> check("\"$s\": ${f.lines} lines: cursor visible, scrolls up to the start", f, f.cursorVisible && f.canScrollUp && f.text == s)
            }
        }
        val twoLines = seen.entries.lastOrNull { it.value.lines == 2 }?.key
        check("a long command that needs two lines here", twoLines, twoLines != null)
        if (twoLines != null) { type(h, twoLines); shot("2_two_lines") }
        val two = field(h)
        val beyond = seen.values.filter { it.lines > 2 }.map { it.height }.distinct()
        check("longer than two lines: all the two-line height", "$beyond vs ${two.height}", beyond.all { kotlin.math.abs(it - two.height) <= 2 })

        // longer than two lines: two lines shown, the cursor visible, the start reachable by scrolling inside the field
        type(h, long)
        val l = field(h)
        check("long: no taller than two lines; cursor visible; scrolls up to the start", l,
            l.lines > 2 && kotlin.math.abs(l.height - two.height) <= 2 && l.cursorVisible && l.canScrollUp && l.text == long)
        shot("3_long_cursor")
        ui { h.bar.input.setSelection(0) }; idle(); Thread.sleep(200)
        val start = field(h)
        check("long: cursor moved to the start shows the first words", start, start.firstVisible && start.cursorVisible)
        shot("4_long_start")

        // the bar stays above the keyboard
        val panelBottom = ui { val loc = IntArray(2); h.bar.input.getLocationOnScreen(loc); loc[1] + h.bar.input.height }
        val ime = imeTop()
        check("input above the keyboard", "input bottom $panelBottom, keyboard top $ime", ime != null && panelBottom <= ime)

        // voice review: the heard text in the field, shown the same way
        val heard = twoLines ?: candidates.first()
        ui { h.bar.input.setText(""); h.controller.showVoiceMessage(GalvanizerBar.VOICE_REVIEW); h.bar.setInput(heard) }
        idle(); Thread.sleep(200)
        val v = field(h); val typed = seen.getValue(heard)
        check("voice review (message card shown): same as typed", "$v vs typed $typed",
            v.lines == typed.lines && kotlin.math.abs(v.height - typed.height) <= 2 && v.cursorVisible && (v.lines > 2 || v.firstVisible) && v.text == heard)
        shot("5_voice_review")

        // a question with option buttons and a long answer typed: the buttons and the input stay on screen
        val cats = listOf("Personal", "Work", "Shopping List", "Cancel")
        ui { h.bar.input.setText(""); h.bar.showChoices("Missing: category (no match for 'travel'; options: Personal, Work, Shopping List). Try: Personal",
            cats.map { it to {} }) }
        idle(); Thread.sleep(300)
        val before = buttonsOnScreen(h, cats, imeTop())
        Log.i("GalvWrap", "| $label | 4 option buttons on screen, empty field (as before this change) | $before | info |")
        type(h, long)
        val k = imeTop()
        val onScreen = buttonsOnScreen(h, cats, k)
        val withButtons = field(h)
        check("options shown, long text typed: the field stays one line", withButtons, withButtons.lines >= 1 && kotlin.math.abs(withButtons.height - empty.height) <= 2)
        check("options shown, long text typed: no button goes off screen that was on screen with the field empty", "$before -> $onScreen",
            before.all { (t, on) -> !on || onScreen[t] == true })
        val inputOk = ui { val loc = IntArray(2); h.bar.input.getLocationOnScreen(loc); k == null || loc[1] + h.bar.input.height <= k }
        check("input above the keyboard with the options", inputOk, inputOk)
        shot("6_options_long")
        // a question with 10 options and Cancel, keyboard up, long text typed: the options scroll, each one can be reached
        val ten = listOf("Never", "Every hour", "Every day", "Every weekday", "Every week", "Every two weeks", "Every month",
            "Every quarter", "Every half year", "Every year", "Cancel")
        val tapped = ArrayList<String>()
        val prompt = "Missing: repeat ('fortnightly' is not one of them; options: ${ten.dropLast(1).joinToString(", ")}). Try: Never"
        ui { h.bar.showChoices(prompt, ten.map { t -> t to { tapped += t; Unit } }) }
        type(h, long)
        val top = ui { _ ->
            var v: View? = buttons(h.bar).first { it.text == "Never" }
            while (v != null && v !is android.widget.ScrollView) v = v.parent as? View
            (v as? android.widget.ScrollView)?.scrollY
        }
        check("10 options: the question starts at its top (scrollY 0)", top, top == 0)
        shot("7_ten_options_top")
        val reach = LinkedHashMap<String, Boolean>()
        for (t in ten) {
            ui { _ -> buttons(h.bar).first { it.text == t }.let { b -> b.requestRectangleOnScreen(Rect(0, 0, b.width, b.height), true) } }
            idle(); Thread.sleep(150)
            reach[t] = buttonsOnScreen(h, listOf(t), imeTop()).getValue(t)
        }
        check("10 options + Cancel: each reachable by scrolling, fully shown above the keyboard", reach, reach.values.all { it })
        shot("8_ten_options_end")
        val clicked = ui { _ -> buttons(h.bar).first { it.text == "Every year" }.performClick() }
        check("the last option can be tapped after scrolling", tapped, clicked && tapped == listOf("Every year"))
        ui { h.bar.clearCard() }

        // the question's hint: one line, the empty height
        ui { h.bar.input.setText("") }
        type(h, "add a plant")
        ui { h.bar.input.onEditorAction(EditorInfo.IME_ACTION_SEND) }
        check("question asked", ui { h.bar.cardMessage }, until { ui { h.bar.cardMessage }?.startsWith("Missing") == true })
        val q = field(h)
        val hint = ui { h.bar.input.hint?.toString() }
        check("question: hint '$hint', one line, empty height", q, q.lines == 1 && q.height == empty.height && hint == GalvanizerBar.ASK_HINT)
        shot("9_question_hint")

        // Enter on the keyboard sends (no new line in the field)
        type(h, "water the fern please")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER); idle()
        check("Enter sends: field cleared, back to one line", field(h), until { ui { h.bar.input.text.isEmpty() } } && field(h).lines == 1)

        assertTrue("failed:\n" + fails.joinToString("\n"), fails.isEmpty())
    }
}
