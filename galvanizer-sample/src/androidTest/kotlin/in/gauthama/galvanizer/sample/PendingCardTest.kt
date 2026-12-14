package `in`.gauthama.galvanizer.sample

import android.content.Intent
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * The pending-question card on the device, with the debug scripted mapper ("water the plant" -> water_plant with no
 * name -> validator Ask with the action) and a 3 s question timeout. Every check is logged (tag GalvM4P) and asserted
 * at the end.
 */
@RunWith(AndroidJUnit4::class)
class PendingCardTest {
    private lateinit var sc: ActivityScenario<PlantsActivity>
    private val fails = ArrayList<String>()
    private val question = "Missing: which plant. Try: fern"

    private fun <T> ui(f: (PlantsActivity) -> T): T { var r: Any? = null; sc.onActivity { r = f(it) }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun card(): String? = ui { it.handle.bar.cardMessage }
    private fun waitCard(ms: Long = 5000, ok: (String?) -> Boolean): String? {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { val c = card(); if (ok(c)) return c; Thread.sleep(30) }
        return card()
    }
    private fun send(text: String) = ui { it.handle.bar.input.setText(text); it.handle.bar.input.onEditorAction(EditorInfo.IME_ACTION_SEND) }
    private fun button(label: String, click: Boolean): Boolean = ui { a ->
        fun find(v: View): Button? = when {
            v is Button && v.text.toString() == label && v.isShown -> v
            v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        find(a.handle.bar)?.let { if (click) it.performClick(); true } ?: false
    }
    private fun pending() = ui { it.handle.controller.hasPending }
    private fun check(case: String, step: String, got: String?, ok: Boolean) {
        val line = "| $case | $step | ${got ?: "(no card)"} | ${if (ok) "pass" else "FAIL"} |"
        Log.i("GalvM4P", line); if (!ok) fails += line
    }
    private fun ask(case: String) {
        send("water the plant")
        val c = waitCard { it == question }
        check(case, "\"water the plant\" -> question", c, c == question && pending())
    }
    /** After a clear: the next input is a new command (the scripted mapper sees it; "the fern" -> no match). */
    private fun nextIsNewCommand(case: String) {
        send("the fern")
        val c = waitCard { it?.startsWith("No matching action on this screen") == true }
        val seen = ui { (it.activeMapper as DebugMappers.Scripted).seen.lastOrNull() }
        check(case, "then \"the fern\" is a new command", "$c (mapper saw \"$seen\")", c?.startsWith("No matching action on this screen") == true && seen == "the fern")
    }

    @Test fun pending_card() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        sc = ActivityScenario.launch(Intent(ctx, PlantsActivity::class.java).putExtra("mapper", "scripted").putExtra("pendingTimeoutMs", 3000L).putExtra("confirmEveryCall", false))
        Log.i("GalvM4P", "| Case | Step | Card | Result |")
        ui { it.handle.bar.toggle.performClick() } // expand

        // 1. the question names the missing param with an example, and has Cancel
        ask("question")
        check("question", "Cancel button shown", card(), button("Cancel", click = false))

        // 2. a correct answer completes the call (the model does not run again)
        val seenBefore = ui { (it.activeMapper as DebugMappers.Scripted).seen.size }
        send("the basil")
        val done = "Done: Mark a plant as watered on a date: name basil, when ${LocalDate.now()}"
        val c2 = waitCard { it == done }
        check("correct answer", "\"the basil\"", c2, c2 == done && ui { "basil" in it.watered } && !pending() &&
            ui { (it.activeMapper as DebugMappers.Scripted).seen.size } == seenBefore)

        // 3. an incomplete answer drops it: message, text back in the input, state cleared
        ask("incomplete answer")
        send("the rose") // not an existing plant
        val c3 = waitCard { it == "Could not complete that, cancelled" }
        val input = ui { it.handle.bar.input.text.toString() }
        check("incomplete answer", "\"the rose\"", "$c3; input box: \"$input\"", c3 == "Could not complete that, cancelled" && input == "the rose" && !pending())

        // 4-7. each clear condition
        ask("Cancel")
        val pressed = button("Cancel", click = true)
        val c4 = waitCard { it == "Cancelled" }
        check("Cancel", "press Cancel", c4, pressed && c4 == "Cancelled" && !pending())
        nextIsNewCommand("Cancel")

        ask("collapse")
        ui { it.handle.bar.toggle.performClick() } // collapse
        check("collapse", "collapse the bar", "expanded=${ui { it.handle.bar.expanded }}", !pending() && !ui { it.handle.bar.expanded })
        ui { it.handle.bar.toggle.performClick() } // expand again
        nextIsNewCommand("collapse")

        ask("screen change")
        ui { it.show("settings") }
        val c6 = waitCard { it == null }
        check("screen change", "go to Settings", c6, !pending() && c6 == null)
        ui { it.show("plants") }
        nextIsNewCommand("screen change")

        ask("timeout (3 s)")
        val t0 = System.currentTimeMillis()
        val c7 = waitCard(6000) { it == null }
        val ms = System.currentTimeMillis() - t0
        check("timeout (3 s)", "wait", "${c7 ?: "(no card)"} after $ms ms", !pending() && c7 == null && ms in 2000..4500) // timed from after the question was seen: a slow emulator sees it late
        nextIsNewCommand("timeout (3 s)")

        sc.close()
        assertTrue("failed:\n" + fails.joinToString("\n"), fails.isEmpty())
    }
}
