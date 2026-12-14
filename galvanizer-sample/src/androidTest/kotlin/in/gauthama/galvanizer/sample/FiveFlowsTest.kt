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
import `in`.gauthama.galvanizer.slm.PromptFormat
import `in`.gauthama.galvanizer.slm.SlmState
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The five flows end to end with the real base model (no adapter), through the bar's views: tap the button, type,
 * Send, read the card, press Confirm. Needs <external files>/models/base100v2.gguf (generic100v2, prompt format 2) on the
 * device. Every flow is recorded with the model's raw answer (tag GalvM4) and asserted at the end, so one failure does not
 * hide the others. Emulator runs: the mapper time limit and the controller deadline are raised through the debug intent
 * extras ([LIMIT_MS], [DEADLINE_MS]); the defaults (10 s) are not changed. No timing is asserted.
 */
@RunWith(AndroidJUnit4::class)
class FiveFlowsTest {
    private lateinit var sc: ActivityScenario<PlantsActivity>
    private val log = ArrayList<String>()
    private val fails = ArrayList<String>()
    private companion object { const val LIMIT_MS = 300_000L; const val DEADLINE_MS = 320_000L }

    private fun <T> ui(f: (PlantsActivity) -> T): T { var r: Any? = null; sc.onActivity { r = f(it) }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun card(): String? = ui { it.handle.bar.cardMessage }
    private fun waitCard(ms: Long = DEADLINE_MS + 5_000, ok: (String) -> Boolean): String? {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { card()?.let { if (ok(it)) return it }; Thread.sleep(50) }
        return card()
    }
    private fun send(text: String) = ui { it.handle.bar.input.setText(text); it.handle.bar.input.onEditorAction(EditorInfo.IME_ACTION_SEND) }
    private fun press(label: String): Boolean = ui { a ->
        fun find(v: View): Button? = when {
            v is Button && v.text.toString() == label && v.isShown -> v
            v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        find(a.handle.bar)?.performClick() ?: false
    }
    /** Presses Confirm on the card and checks the card after it. */
    private fun confirm(flow: String, ok: (String) -> Boolean) {
        val t = System.currentTimeMillis()
        val pressed = press("Confirm")
        val got = waitCard { it.startsWith("Done:") || it.startsWith("Couldn't") }
        check("$flow: confirm", "(Confirm)", got, pressed && got != null && ok(got), System.currentTimeMillis() - t)
    }
    private fun raw(): String = ui { it.mapper.lastTiming?.raw ?: "-" }
    private fun check(flow: String, sentence: String, got: String?, ok: Boolean, ms: Long, raw: String = "-") {
        val line = "| $flow | $sentence | $raw | ${got ?: "(no card)"} | ${if (ok) "pass" else "FAIL"} | $ms |"
        log += line; Log.i("GalvM4", line); if (!ok) fails += line
    }
    /** Sends [sentence], waits for a card other than the busy ones. */
    private fun step(flow: String, sentence: String, ok: (String) -> Boolean): String? {
        val t0 = System.currentTimeMillis()
        send(sentence)
        val before = ui { it.mapper.lastTiming }
        val got = waitCard { it != "Thinking…" && it != "Getting ready…" }
        val r = ui { it.mapper.lastTiming }.takeIf { it !== before }?.raw ?: "-"
        check(flow, sentence, got, got != null && ok(got), System.currentTimeMillis() - t0, r)
        return got
    }

    @Test fun five_flows() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        sc = ActivityScenario.launch(Intent(ctx, PlantsActivity::class.java).putExtra("timeLimitMs", LIMIT_MS).putExtra("deadlineMs", DEADLINE_MS))
        Log.i("GalvM4", "| Flow | Sentence | Model answer | Card | Result | ms |")
        // expand -> prepare(): "Getting ready…" until loaded
        ui { it.handle.bar.toggle.performClick() }
        val t0 = System.currentTimeMillis()
        val busy = waitCard(5000) { it == "Getting ready…" }
        val end = System.currentTimeMillis() + 300_000
        while (ui { it.mapper.state } != SlmState.Ready && System.currentTimeMillis() < end) Thread.sleep(50)
        check("getting ready", "(expand)", "$busy -> ${ui { it.mapper.state }}", busy == "Getting ready…" && ui { it.mapper.state } == SlmState.Ready, System.currentTimeMillis() - t0)
        check("prompt format from the model file", "-", "${ui { it.mapper.format }}", ui { it.mapper.format } == PromptFormat.V2, 0)
        check("test limits", "-", "time limit ${ui { it.mapper.config.timeLimitMs }} ms, deadline ${ui { it.handle.controller.deadlineMs }} ms",
            ui { it.mapper.config.timeLimitMs } == LIMIT_MS && ui { it.handle.controller.deadlineMs } == DEADLINE_MS, 0)

        check("confirm every call (sample setting)", "-", "${ui { it.handle.controller.confirmEveryCall }}", ui { it.handle.controller.confirmEveryCall }, 0)
        // 0. guard: a sentence that says not to do something gets the reason; the model does not run
        val runs = ui { it.mapper.lastTiming }
        step("guard", "don't delete the basil") { it == "Please say what you want to do" }
        check("guard: no model run, nothing deleted", "-", ui { it.plants.toString() }, ui { it.mapper.lastTiming } === runs && ui { "basil" in it.plants }, 0)

        // 1. call: confirm first (confirmEveryCall), then Done
        step("call", "add a plant called rose") { it == "Add a plant to the list: name rose" }
        check("call: not run before confirm", "-", ui { it.plants.toString() }, ui { "rose" !in it.plants }, 0)
        confirm("call") { it == "Done: Add a plant to the list: name rose" }
        check("call: handler ran", "-", ui { it.plants.toString() }, ui { "rose" in it.plants }, 0)

        // 2. unsure: the model never says unsure on its own; the mapper's time limit set to 1 ms gives Unsure + reason
        val cfg = ui { it.mapper.config }
        ui { it.mapper.configure(cfg.copy(timeLimitMs = 1)) }
        step("unsure (time limit 1 ms)", "water the fern") { it.startsWith("Took too long, try again\nTry: \"") }
        ui { it.mapper.configure(cfg) }

        // 3. no match
        step("no match", "order a pizza") { it.startsWith("No matching action on this screen\nTry: \"") }

        // 4. ask: one question naming the missing params; the one answer is checked alone (no model run)
        step("ask", "water the plant") { it == "Missing: which plant. Try: fern" }
        // format 2: the model names the action and marks the missing plant itself (not a bare "ask")
        val askRaw = raw()
        check("ask: model names the action and the missing plant", "water the plant", askRaw, askRaw.trim().startsWith("water_plant|") && "name=?" in askRaw, 0, askRaw)
        step("ask: answer", "the fern") { it == "Mark a plant as watered on a date: name fern, when ${java.time.LocalDate.now()}" }
        confirm("ask") { it == "Done: Mark a plant as watered on a date: name fern, when ${java.time.LocalDate.now()}" }

        // 5. destructive confirm
        step("destructive", "delete the basil") { it == "Delete a plant from the list: name basil" }
        check("destructive: not run before confirm", "-", ui { it.plants.toString() }, ui { "basil" in it.plants }, 0)
        val t1 = System.currentTimeMillis()
        val pressed = press("Confirm")
        val done = waitCard { it.startsWith("Done:") }
        check("destructive: confirm", "(Confirm)", done, pressed && done == "Done: Delete a plant from the list: name basil" && ui { "basil" !in it.plants }, System.currentTimeMillis() - t1)

        Log.i("GalvM4", "plants at the end: ${ui { it.plants }}")
        sc.close()
        assertTrue("failed flows:\n" + fails.joinToString("\n"), fails.isEmpty())
    }
}
