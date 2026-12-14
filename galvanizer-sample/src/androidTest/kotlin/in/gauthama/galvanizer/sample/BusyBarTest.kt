package `in`.gauthama.galvanizer.sample

import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `in`.gauthama.galvanizer.android.GalvanizerBar
import `in`.gauthama.galvanizer.core.ActionSpec
import `in`.gauthama.galvanizer.core.Completion
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.Mapper
import `in`.gauthama.galvanizer.core.galvanizer
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.Collections

/**
 * The bar while a handler runs, on the device. The test re-attaches the bar of PlantsActivity (same bar, new controller)
 * to a registry with an async action it ends itself, and a scripted mapper. Every check is logged (tag GalvBusy) and
 * asserted at the end.
 */
@RunWith(AndroidJUnit4::class)
class BusyBarTest {
    private lateinit var sc: ActivityScenario<PlantsActivity>
    private lateinit var h: GalvanizerBar.Handle
    private val fails = ArrayList<String>()
    @Volatile private var completion: Completion? = null
    private val seen = Collections.synchronizedList(ArrayList<String>())
    private val added = Collections.synchronizedList(ArrayList<String>())

    private val registry = galvanizer {
        screens("main")
        action("add_plant", "Add a plant") { text("name"); handler { added += it.text("name") }; inverse { added -= it.text("name") } }
        action("save_note", "Save a note") { text("text"); handlerAsync { _, done -> completion = done } } // default 10 s
        action("hang_note", "Hang") { text("text"); timeoutMs(1500); handlerAsync { _, _ -> } }
    }
    private val mapper = object : Mapper {
        override fun map(sentence: String, actions: List<ActionSpec>, today: LocalDate): MapResult {
            seen += sentence
            if (sentence == "slow rose") Thread.sleep(5000)
            val w = sentence.split(" ")
            return when (w[0]) { "add", "slow" -> MapResult.Call("add_plant", mapOf("name" to w.last())); "save" -> MapResult.Call("save_note", mapOf("text" to w.last())); "hang" -> MapResult.Call("hang_note", mapOf("text" to w.last())); else -> MapResult.None }
        }
    }

    private fun <T> ui(f: (PlantsActivity) -> T): T { var r: Any? = null; sc.onActivity { r = f(it) }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun card(): String? = ui { h.bar.cardMessage }
    private fun waitCard(ms: Long = 5000, ok: (String?) -> Boolean): String? {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { val c = card(); if (ok(c)) return c; Thread.sleep(30) }
        return card()
    }
    private fun send(text: String) = ui { h.bar.input.setText(text); h.bar.input.onEditorAction(EditorInfo.IME_ACTION_SEND) }
    /** The visible button with [label]: null if none, else whether it is enabled. */
    private fun button(label: String, click: Boolean = false): Boolean? = ui { _ ->
        fun find(v: View): Button? = when {
            v is Button && v.text.toString() == label && v.isShown -> v
            v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        find(h.bar)?.let { if (click) it.performClick(); it.isEnabled }
    }
    private fun check(step: String, got: Any?, ok: Boolean) {
        val line = "| $step | $got | ${if (ok) "pass" else "FAIL"} |"
        Log.i("GalvBusy", line); if (!ok) fails += line
    }
    private data class State(val enabled: Boolean, val hint: String, val mark: Boolean, val button: String, val focused: Boolean)
    private fun state() = ui { State(h.bar.input.isEnabled, h.bar.input.hint.toString(), h.bar.toggle.foreground != null, h.bar.toggle.contentDescription.toString(), h.bar.input.hasFocus()) }

    @After fun close() { if (::sc.isInitialized) sc.close() }

    @Test fun busyBar() {
        sc = ActivityScenario.launch(PlantsActivity::class.java)
        h = ui { a -> GalvanizerBar.attach(a, registry, mapper) { "main" }.also { it.bar.expand() } }

        send("add rose")
        var c = waitCard { it?.startsWith("Done") == true }
        check("add rose -> Done with Undo", "$c, Undo enabled=${button("Undo")}", c == "Done: Add a plant: name rose" && button("Undo") == true)

        send("save x")
        c = waitCard { it == "Working…" }
        var s = state()
        check("save x -> Working…", c, c == "Working…")
        check("busy: text field disabled, hint and button say busy, progress mark", s,
            !s.enabled && s.hint == "Busy: Working" && s.mark && s.button.endsWith("busy: Working"))
        check("busy: Undo of the last command not usable (not on the card)", "Undo=${button("Undo")}", button("Undo") != true)
        check("busy: no Cancel during a handler", "Cancel=${button("Cancel")}", button("Cancel") == null)

        ui { h.controller.submit("add tulip") } // the field is disabled; a programmatic submit must still be rejected
        c = card(); s = state()
        val typed = ui { h.bar.input.text.toString() }
        check("programmatic second submit rejected, text back", "$c, input '$typed', mapper saw ${seen.toList()}",
            c == "Still working on the last one" && typed == "add tulip" && "add tulip" !in seen && !s.enabled)

        ui { h.bar.collapse() }
        s = state()
        check("collapsed while working: progress mark on the button", s, s.mark)
        ui { h.bar.expand() }
        s = state(); c = card()
        check("expanded again: still busy", "$c $s", c == "Working…" && !s.enabled)

        val cpl = completion!!
        Thread { cpl.ok() }.apply { start(); join() } // done from a background thread
        c = waitCard { it?.startsWith("Done") == true }
        Thread.sleep(300)
        s = state()
        check("ok -> Done, field enabled and focused, mark gone, hint back", "$c $s",
            c == "Done: Save a note: text x" && s.enabled && s.focused && !s.mark && s.hint == "Type a command…" && !s.button.contains("busy"))

        completion = null
        ui { h.bar.input.setText("") }
        send("hang y") // never ends
        c = waitCard(4000) { it?.startsWith("The app did not confirm") == true }
        Thread.sleep(300)
        s = state()
        check("timeout -> honest message, no Undo, field enabled and focused", "$c, Undo=${button("Undo")} $s",
            c == "The app did not confirm that it finished. It may still finish; check before trying again." && button("Undo") == null && s.enabled && s.focused && !s.mark)

        send("slow rose")
        c = waitCard { it == "Thinking…" }
        val cancel = button("Cancel")
        s = state()
        check("thinking: Cancel offered, field disabled", "$c, Cancel=$cancel $s", c == "Thinking…" && cancel == true && !s.enabled && s.mark)
        button("Cancel", click = true)
        c = waitCard { it == "Cancelled" }
        Thread.sleep(5500)
        s = state()
        check("Cancel -> Cancelled, late result dropped, field enabled", "$c ${card()} added=${added.toList()} $s",
            card() == "Cancelled" && added == listOf("rose") && s.enabled && !s.mark)

        assertTrue("failed: $fails", fails.isEmpty())
    }
}
