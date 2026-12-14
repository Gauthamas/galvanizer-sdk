package `in`.gauthama.galvanizer.sample

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.Button
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.gauthama.galvanizer.android.GalvanizerBar
import `in`.gauthama.galvanizer.core.GuidedStep
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Guided mode (0.8.0) in the sample's "care" screen, scripted mapper: questions one at a time with option buttons that
 * scroll (10 care tasks) and controls fixed below, a free-text answer in the two-line field, the summary card with lines
 * to change and Confirm, a first sentence with every value, rotation in the middle of a session, and what TalkBack hears
 * (each question announced once with its progress; summary lines read "label: value" with "change"). Run it at each
 * font scale and width (instrumentation argument "label" names the screenshots, in the app's files/shots). Checks are
 * logged (tag GalvGuided) and asserted at the end.
 */
@RunWith(AndroidJUnit4::class)
class GuidedBarTest {
    private lateinit var sc: ActivityScenario<PlantsActivity>
    private val fails = ArrayList<String>()
    private val label = InstrumentationRegistry.getArguments().getString("label") ?: "default"
    private val tasks = listOf("Water", "Feed", "Repot", "Prune", "Mist the leaves", "Rotate the pot", "Clean the leaves", "Check for pests",
        "Take cuttings", "Move to the sun")

    private fun <T> ui(f: (PlantsActivity) -> T): T { var r: Any? = null; sc.onActivity { r = f(it) }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun check(step: String, got: Any?, ok: Boolean) {
        val line = "| $label | $step | $got | ${if (ok) "pass" else "FAIL"} |"
        Log.i("GalvGuided", line); if (!ok) fails += line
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
    @After fun close() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.setOnAccessibilityEventListener(null)
        if (::sc.isInitialized) sc.close()
    }
    /** TalkBack announcements (TYPE_ANNOUNCEMENT), in order. */
    private val said = java.util.Collections.synchronizedList(ArrayList<String>())
    private fun listen() = InstrumentationRegistry.getInstrumentation().uiAutomation.setOnAccessibilityEventListener { e ->
        if (e.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT) said += e.text.joinToString(" ")
    }

    private fun h(): GalvanizerBar.Handle = ui { it.handle }
    private fun card(): String? = ui { it.handle.bar.cardMessage }
    private fun step(): GuidedStep? = ui { it.handle.controller.guidedStep }
    private fun send(text: String) {
        ui { a -> a.handle.bar.input.setText("") }; idle()
        InstrumentationRegistry.getInstrumentation().sendStringSync(text); idle()
        ui { a -> a.handle.bar.input.onEditorAction(EditorInfo.IME_ACTION_SEND) }; idle(); Thread.sleep(300)
    }
    private fun imeTop(): Int? = ui { a ->
        val i = ViewCompat.getRootWindowInsets(a.window.decorView) ?: return@ui null
        if (!i.isVisible(WindowInsetsCompat.Type.ime())) null else a.window.decorView.height - i.getInsets(WindowInsetsCompat.Type.ime()).bottom
    }
    private fun buttons(v: View): List<Button> = if (v is Button) listOf(v) else if (v is ViewGroup) (0 until v.childCount).flatMap { buttons(v.getChildAt(it)) } else emptyList()
    private fun shownButtons(): List<String> = ui { a -> buttons(a.handle.bar).filter { it.isShown }.map { it.text.toString() } }
    /** Scrolls [t] into view (as a finger would) and says whether it is then fully shown, above the keyboard if it is up. */
    private fun reachable(t: String): Boolean {
        ui { a -> buttons(a.handle.bar).first { it.isShown && it.text == t }.let { b -> b.requestRectangleOnScreen(Rect(0, 0, b.width, b.height), true) } }
        idle(); Thread.sleep(150)
        val limit = imeTop()
        return ui { a ->
            val b = buttons(a.handle.bar).first { it.isShown && it.text == t }
            val r = Rect(); val loc = IntArray(2); b.getLocationOnScreen(loc)
            b.getGlobalVisibleRect(r) && r.height() == b.height && (limit == null || loc[1] + b.height <= limit)
        }
    }
    private fun tap(t: String): Boolean {
        if (!reachable(t)) return false
        val ok = ui { a -> buttons(a.handle.bar).first { it.isShown && it.text == t }.performClick() }
        idle(); Thread.sleep(300); return ok
    }

    @Test fun guidedFormOnTheCareScreen() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        sc = ActivityScenario.launch(Intent(ctx, PlantsActivity::class.java).putExtra("mapper", "scripted").putExtra("confirmEveryCall", false))
        ui { a -> a.show("care"); a.handle.bar.expand() }
        check("configuration", ui { a -> a.resources.configuration.let { "font ${it.fontScale}, ${it.screenWidthDp} dp wide" } }, true)
        check("keyboard shown", imeTop(), until(10_000) { imeTop() != null })

        // 1. the first sentence names nothing: the first question, its items as buttons, Cancel fixed below
        listen()
        send("plan care")
        check("question 1: which plant", card(), until { card()?.startsWith("Which plant (1 of 4)") == true })
        check("question 1: buttons", shownButtons(), shownButtons().containsAll(listOf("fern", "basil", "Cancel")))
        shot("1_which_plant")
        check("tap basil", step(), tap("basil"))

        // 2. ten care tasks with the keyboard up: every one reachable by scrolling; Back and Cancel stay on screen
        check("question 2: care task", card(), until { card()?.startsWith("Care task (2 of 4)") == true })
        ui { a -> a.handle.bar.setInput("") } // the field focused, keyboard up (as when the user taps it)
        until(5000) { imeTop() != null }
        shot("2_ten_tasks_top")
        val reach = tasks.associateWith { reachable(it) }
        check("10 tasks: each reachable by scrolling, fully shown above the keyboard", reach.filterValues { !it }.keys, reach.values.all { it })
        val controls = listOf("Back", "Cancel").associateWith { reachable(it) }
        check("controls Back and Cancel fully shown without scrolling the options away", controls, controls.values.all { it })
        shot("3_ten_tasks_end")
        check("tap Check for pests (the 8th)", step(), tap("Check for pests"))
        val q2 = said.toList()
        check("TalkBack: questions 1 and 2 each said once, with progress and options", q2,
            q2.count { it == "Which plant, 1 of 4, 2 options" } == 1 && q2.count { it == "Care task, 2 of 4, 10 options" } == 1)

        // 3. a date by typing, a bare hour asks am or pm with two buttons
        check("question 3: day, no options, field focused", card(), until { card()?.startsWith("Day (3 of 4)") == true } && ui { a -> a.handle.bar.input.hasFocus() })
        send("friday")
        check("question 4: time", card(), until { card()?.startsWith("Time (4 of 4)") == true })
        send("8")
        check("am or pm as two buttons", shownButtons(), until { shownButtons().containsAll(listOf("8:00 am", "8:00 pm")) })
        shot("4_am_pm")
        tap("8:00 pm")

        // 4. the summary: one line per field, Cancel and Confirm fixed below, keyboard closed
        check("summary shown", card(), until { card()?.startsWith("Plan care for a plant: check, then Confirm") == true })
        val lines = shownButtons()
        check("summary lines", lines, lines.containsAll(listOf("Which plant: basil", "Care task: Check for pests", "Time: 8:00 pm", "How long: No length",
            "Repeat: Never", "Note: No note", "Cancel", "Confirm")))
        check("keyboard closed on the summary", imeTop(), until { imeTop() == null })
        check("Confirm and Cancel fully shown", listOf("Cancel", "Confirm").map { reachable(it) }, listOf("Cancel", "Confirm").all { reachable(it) })
        shot("5_summary")
        val sumSaid = said.toList()
        check("TalkBack: day, time, am/pm and the summary each said once", sumSaid.drop(q2.size), sumSaid.count { it.startsWith("Day, 3 of 4") } == 1 &&
            sumSaid.count { it.startsWith("Time, 4 of 4") } == 1 && sumSaid.count { it == "Summary, Plan care for a plant, 7 values. Check, then Confirm." } == 1)
        val line = ui { a -> buttons(a.handle.bar).first { it.text == "Which plant: basil" }.createAccessibilityNodeInfo() }
        val change = line.actionList.firstOrNull { it.id == AccessibilityNodeInfo.ACTION_CLICK }?.label
        check("TalkBack: a summary line reads its text, with the action \"change\"", "${line.text} / $change", line.text == "Which plant: basil" && change == "change")

        // 5. change the note from its line: a long free-text answer in the two-line field, as typed
        tap("Note: No note")
        check("note question", card(), until { card() == "Note, now No note" == true })
        val note = "use rain water from the blue can and do not let the soil stay wet"
        ui { a -> a.handle.bar.setInput("") }; idle()
        InstrumentationRegistry.getInstrumentation().sendStringSync(note); idle(); Thread.sleep(300)
        val two = ui { a -> a.handle.bar.input.lineCount to a.handle.bar.input.text.toString() }
        check("free text wraps in the field (two lines or more, text kept; a 'do not' in it is no negation)", two, two.first >= 2 && two.second == note)
        val ctl = listOf("Skip", "Done", "Cancel").associateWith { reachable(it) }
        check("with the note on two lines: Skip, Done, Cancel fully shown above the keyboard", ctl to imeTop(), ctl.values.all { it } && imeTop() != null)
        shot("6_note_typed")
        ui { a -> a.handle.bar.input.onEditorAction(EditorInfo.IME_ACTION_SEND) }; idle(); Thread.sleep(300)
        check("back on the summary with the note", shownButtons(), until { shownButtons().contains("Note: $note") })
        tap("Confirm")
        check("handler ran once with every value", ui { it.care.toList() }, until { ui { a -> a.care.size } == 1 } &&
            ui { a -> a.care.single().startsWith("basil, pests, ") && a.care.single().endsWith(", 20:00, never, $note") })
        check("done message", card(), until { card()?.startsWith("Done: ") == true })

        // 6. a first sentence with every required value: the summary at once
        send("plan to repot the basil on saturday at 10 am")
        check("full first sentence: summary at once", card(), until { card()?.startsWith("Plan care for a plant: check, then Confirm") == true })
        tap("Confirm")
        check("second plan saved", ui { it.care.toList() }, until { ui { a -> a.care.size } == 2 } && ui { a -> a.care[1].startsWith("basil, repot, ") && a.care[1].contains(", 10:00, ") })

        // 7. rotation (recreate) in the middle: the session comes back at the same question
        send("plan care")
        until { card()?.startsWith("Which plant") == true }
        tap("fern")
        until { card()?.startsWith("Care task (2 of 4)") == true }
        sc.recreate(); idle(); Thread.sleep(800)
        ui { a -> if (a.screen != "care") a.show("care") }
        check("after recreate: same question", card(), until { card()?.startsWith("Care task (2 of 4)") == true })
        check("after recreate: fern kept", (step() as? GuidedStep.Question)?.let { "ok" }, ui { a -> a.handle.controller.guidedSnapshot()?.first?.values?.get("plant") } == "fern")
        tap("Cancel")
        check("cancelled", card(), until { card() == "Cancelled" })

        assertTrue("failed checks:\n" + fails.joinToString("\n"), fails.isEmpty())
    }
}
