package `in`.gauthama.galvanizer.android

import `in`.gauthama.galvanizer.core.ActionSpec
import `in`.gauthama.galvanizer.core.Completion
import `in`.gauthama.galvanizer.core.ExecResult
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.Mapper
import `in`.gauthama.galvanizer.core.galvanizer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay

/** Scripted fake mapper: per exact sentence a delay and a result; records every sentence it was given. */
class SlowFakeMapper(private val script: Map<String, Pair<Long, MapResult>>) : Mapper {
    val calls: MutableList<Pair<String, List<String>>> = Collections.synchronizedList(ArrayList())
    val sentences: List<String> get() = synchronized(calls) { calls.map { it.first } }
    override fun map(sentence: String, actions: List<ActionSpec>, today: LocalDate): MapResult {
        calls += sentence to actions.map { it.name }
        val (ms, r) = script[sentence] ?: (0L to MapResult.None)
        Thread.sleep(ms)
        return r
    }
}

/** Records every card; buttons are kept so the test can press them. */
class FakeUi : BarUi {
    val cards: MutableList<String> = Collections.synchronizedList(ArrayList())
    @Volatile var action: Pair<String, () -> Unit>? = null
    @Volatile var confirm: Pair<() -> Unit, () -> Unit>? = null
    @Volatile var choices: List<Pair<String, () -> Unit>> = emptyList()
    @Volatile var cancelQuestion: (() -> Unit)? = null
    @Volatile var typed: String = ""
    val last: String? get() = cards.lastOrNull()
    @Volatile var cancelBusy: (() -> Unit)? = null
    /** Thread of the latest call; every call must come on the controller's main executor. */
    @Volatile var thread: Thread? = null
    override fun showBusy(message: String, onCancel: (() -> Unit)?) { thread = Thread.currentThread(); cancelBusy = onCancel; cards += "busy: $message" }
    override fun showMessage(message: String, action: Pair<String, () -> Unit>?) { thread = Thread.currentThread(); this.action = action; cards += "msg: $message" + (action?.let { " [${it.first}]" } ?: "") }
    override fun showConfirm(preview: String, onConfirm: () -> Unit, onCancel: () -> Unit) { confirm = onConfirm to onCancel; cards += "confirm: $preview" }
    override fun showChoices(prompt: String, choices: List<Pair<String, () -> Unit>>) { this.choices = choices; cards += "choices: $prompt ${choices.map { it.first }}" }
    override fun showQuestion(question: String, onCancel: () -> Unit) { cancelQuestion = onCancel; cards += "ask: $question" }
    override fun setInput(text: String) { typed = text; cards += "input: $text" }
    override fun clearCard() { cards += "clear" }
}

class CommandControllerTest {
    private val plants = Collections.synchronizedList(ArrayList<String>())
    private val started = Collections.synchronizedList(ArrayList<String>())
    private val handlerThreads = Collections.synchronizedList(ArrayList<Thread>())
    @Volatile private var completion: Completion? = null
    private val io = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(io.asCoroutineDispatcher())
    private val deadScope = CoroutineScope(Job()).also { it.cancel() }
    private val bought = Collections.synchronizedList(ArrayList<String>())
    private val reg = galvanizer {
        screens("plants", "settings")
        action("add_plant", "Add a plant") {
            text("name", label = "plant name", example = "rose"); availableOn("plants")
            handler { plants += it.text("name") }; inverse { plants -= it.text("name") }
        }
        action("water_plant", "Water a plant") {
            text("name", label = "which plant", example = "fern"); availableOn("plants")
            handler { if (it.text("name") !in plants) error("no plant called ${it.text("name")}") }
        }
        action("delete_plant", "Delete a plant") { text("name", label = "which plant", example = "fern"); availableOn("plants"); destructive(); handler { plants -= it.text("name") } }
        action("buy", "Buy something") {
            text("item", label = "what to buy", example = "soap"); date("when"); availableOn("plants")
            handler { bought += "${it.text("item")} ${it.date("when")}" }
        }
        action("set_units", "Set the units") { choice("units", "metric", "imperial"); availableOn("settings"); handler {} }
        // async: the test ends the handler (and the inverse) through the stored Completion
        action("save_note", "Save a note") {
            text("text", example = "milk"); availableOn("plants", "settings"); timeoutMs(300)
            handlerAsync { v, done -> handlerThreads += Thread.currentThread(); started += "save ${v.text("text")}"; completion = done }
            inverseAsync { v, done -> started += "unsave ${v.text("text")}"; completion = done }
        }
        action("crash_note", "Crash") { text("text"); availableOn("plants"); handlerAsync { _, _ -> error("boom") } }
        action("drop_note", "Drop a note") { text("text"); availableOn("plants"); destructive(); handlerAsync { _, done -> completion = done } }
        action("slow_save", "Save slowly") {
            text("text"); availableOn("plants")
            handlerSuspend(scope) { v -> delay(100); if (v.text("text") == "bad") error("disk full"); started += "suspended ${v.text("text")}" }
        }
        action("dead_save", "Save in a closed scope") { text("text"); availableOn("plants"); handlerSuspend(deadScope) { started += "never" } }
    }
    private val main = Executors.newSingleThreadExecutor()
    private val bg = Executors.newCachedThreadPool()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val ui = FakeUi()
    @Volatile private var screen = "plants"

    @After fun stop() { main.shutdownNow(); bg.shutdownNow(); timer.shutdownNow(); io.shutdownNow() }
    private val mainThread: Thread by lazy { main.submit<Thread> { Thread.currentThread() }.get() }
    /** Ends the async handler from another thread, as a database or network callback would. */
    private fun fromBackground(f: (Completion) -> Unit) { val c = completion!!; Thread { f(c) }.apply { start(); join() } }

    private fun controller(m: Mapper, deadlineMs: Long = 2000, pendingTimeoutMs: Long = 30_000) =
        CommandController(reg, m, ui, { screen }, main, bg, timer, { LocalDate.parse("2026-12-02") }, deadlineMs, pendingTimeoutMs)
    private fun onMain(f: () -> Unit) = main.submit(f).get()
    private fun until(ms: Long = 3000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue("timed out; cards ${ui.cards}", cond())
    }
    private fun call(a: String, vararg kv: Pair<String, String>) = 0L to MapResult.Call(a, mapOf(*kv))
    private val bareAsk = 0L to MapResult.Ask("Please say the whole command")

    // ---- the plain flows ----
    @Test fun call_runs_and_undo_uses_the_inverse() {
        val c = controller(SlowFakeMapper(mapOf("add a plant called fern" to call("add_plant", "name" to "fern"))))
        onMain { c.submit("add a plant called fern") }
        until { ui.last == "msg: Done: Add a plant: name fern [Undo]" }
        assertEquals(listOf("fern"), plants)
        onMain { ui.action!!.second() }
        until { ui.last == "msg: Undone" }
        assertEquals(emptyList<String>(), plants)
    }

    @Test fun destructive_needs_confirm() {
        plants += "fern"
        val c = controller(SlowFakeMapper(mapOf("delete the fern" to call("delete_plant", "name" to "fern"))))
        onMain { c.submit("delete the fern") }
        until { ui.last == "confirm: Delete a plant: name fern" }
        assertEquals(listOf("fern"), plants)
        onMain { ui.confirm!!.second() }
        until { ui.last == "msg: Cancelled" }
        assertEquals(listOf("fern"), plants)
        onMain { c.submit("delete the fern") }
        until { ui.last == "confirm: Delete a plant: name fern" }
        onMain { ui.confirm!!.first() }
        until { ui.last == "msg: Done: Delete a plant: name fern" }
        assertEquals(emptyList<String>(), plants)
    }

    @Test fun unsure_offers_candidates_and_remaps_with_the_chosen_one() {
        val m = SlowFakeMapper(mapOf("do the fern" to (0L to MapResult.Unsure(listOf("add_plant", "water_plant")))))
        val c = controller(m)
        onMain { c.submit("do the fern") }
        until { ui.last == "choices: Did you mean: [Add a plant, Water a plant]" }
        onMain { ui.choices[0].second() }
        until { m.calls.size == 2 }
        assertEquals("do the fern" to listOf("add_plant"), m.calls[1])
    }

    @Test fun unsure_reason_without_candidates_is_a_message() {
        val c = controller(SlowFakeMapper(mapOf("x" to (0L to MapResult.Unsure(emptyList(), "Took too long, try again")))))
        onMain { c.submit("x") }
        until { ui.last == "msg: Took too long, try again" }
    }

    @Test fun none_is_no_match() {
        val c = controller(SlowFakeMapper(emptyMap()))
        onMain { c.submit("order a pizza") }
        until { ui.last == "msg: No matching action on this screen" }
    }

    @Test fun handler_failure_is_shown() {
        val c = controller(SlowFakeMapper(mapOf("water the rose" to call("water_plant", "name" to "rose"))))
        onMain { c.submit("water the rose") }
        until { ui.last == "msg: Couldn't do that: an unexpected error in the app (IllegalStateException: no plant called rose)" } // 0.9.0: a plain exception is explained
    }

    // ---- Ask ----
    @Test fun bare_ask_keeps_nothing_and_two_commands_never_share_text() {
        plants += "fern"
        val m = SlowFakeMapper(mapOf("order a pizza" to bareAsk, "water the fern" to call("water_plant", "name" to "fern")))
        val c = controller(m)
        onMain { c.submit("order a pizza") }
        until { ui.last == "msg: Please say the whole command" }
        assertFalse(c.hasPending)
        onMain { c.submit("water the fern") }
        until { ui.last == "msg: Done: Water a plant: name fern" }
        assertEquals(listOf("order a pizza", "water the fern"), m.sentences) // each sentence alone
    }

    @Test fun delete_the_basil_after_earlier_commands_deletes_only_the_basil() {
        plants += listOf("fern", "basil")
        // the M4 emulator sequence; the model would answer "delete fern" for any sentence still holding "fern"
        val m = SlowFakeMapper(mapOf(
            "order a pizza" to bareAsk,
            "water the plant" to call("water_plant"),                         // -> Ask (which plant)
            "delete the basil" to call("delete_plant", "name" to "basil"),
            "order a pizza water the plant the fern delete the basil" to call("delete_plant", "name" to "fern"),
        ))
        val c = controller(m)
        onMain { c.submit("order a pizza") }
        until { ui.last == "msg: Please say the whole command" }
        onMain { c.submit("water the plant") }
        until { ui.last == "ask: Missing: which plant. Try: fern" }
        onMain { c.submit("the fern") }                                        // the answer: no model run
        until { ui.last == "msg: Done: Water a plant: name fern" }
        onMain { c.submit("delete the basil") }
        until { ui.last == "confirm: Delete a plant: name basil" }
        onMain { ui.confirm!!.first() }
        until { ui.last == "msg: Done: Delete a plant: name basil" }
        assertEquals(listOf("fern"), plants)
        assertEquals(listOf("order a pizza", "water the plant", "delete the basil"), m.sentences)
    }

    @Test fun buy_something_names_every_missing_param_and_soap_today_fills_both() {
        val m = SlowFakeMapper(mapOf("buy something" to call("buy", "item" to "something")))
        val c = controller(m)
        onMain { c.submit("buy something") }
        until { ui.last == "ask: Missing: what to buy, when. Try: soap today" }
        assertTrue(c.hasPending)
        onMain { c.submit("soap today") }
        until { ui.last == "msg: Done: Buy something: item soap, when 02-12-2026" }
        assertEquals(listOf("soap 2026-12-02"), bought)
        assertEquals(listOf("buy something"), m.sentences) // the model ran once
        assertFalse(c.hasPending)
    }

    @Test fun an_answer_that_fills_only_one_drops_the_command_and_clears_the_state() {
        val m = SlowFakeMapper(mapOf("buy something" to call("buy", "item" to "something")))
        val c = controller(m)
        onMain { c.submit("buy something") }
        until { ui.last == "ask: Missing: what to buy, when. Try: soap today" }
        onMain { c.submit("soap") }
        until { ui.cards.takeLast(2) == listOf("msg: Could not complete that, cancelled", "input: soap") }
        assertFalse(c.hasPending); assertEquals(emptyList<String>(), bought)
        onMain { c.submit("today") } // a new command now, not an answer
        until { m.sentences == listOf("buy something", "today") }
    }

    @Test fun a_new_command_typed_as_the_answer_is_dropped_and_goes_back_to_the_input() {
        plants += listOf("fern", "basil")
        val m = SlowFakeMapper(mapOf("water the plant" to call("water_plant")))
        val c = controller(m)
        onMain { c.submit("water the plant") }
        until { ui.last == "ask: Missing: which plant. Try: fern" }
        onMain { c.submit("delete the basil") }
        until { ui.cards.takeLast(2) == listOf("msg: Could not complete that, cancelled", "input: delete the basil") }
        assertEquals("delete the basil", ui.typed)
        assertEquals(listOf("water the plant"), m.sentences)
        assertEquals(listOf("fern", "basil"), plants)
        assertFalse(c.hasPending)
    }

    @Test fun a_placeholder_is_never_accepted() {
        val m = SlowFakeMapper(mapOf("add it" to call("add_plant", "name" to "it")))
        val c = controller(m)
        onMain { c.submit("add it") }
        until { ui.last == "ask: Missing: plant name. Try: rose" }
        onMain { c.submit("something") }
        until { ui.last == "input: something" }
        assertEquals(emptyList<String>(), plants)
    }

    // ---- clear conditions: after each, the next input is a new command (goes to the model) ----
    private fun pendingThen(c: CommandController, m: SlowFakeMapper, clear: () -> Unit) {
        onMain { c.submit("water the plant") }
        until { ui.last == "ask: Missing: which plant. Try: fern" }
        clear()
        until { !c.hasPending }
        onMain { c.submit("the fern") }
        until { m.sentences.last() == "the fern" }
    }

    @Test fun clears_on_collapse() {
        val m = SlowFakeMapper(mapOf("water the plant" to call("water_plant"))); val c = controller(m)
        pendingThen(c, m) { onMain { c.onCollapsed() } }
    }

    @Test fun clears_on_screen_change() {
        val m = SlowFakeMapper(mapOf("water the plant" to call("water_plant"))); val c = controller(m)
        pendingThen(c, m) { screen = "settings"; onMain { c.onScreenChanged() }; screen = "plants" }
    }

    @Test fun clears_when_the_screen_changed_without_notice() {
        val m = SlowFakeMapper(mapOf("water the plant" to call("water_plant"))); val c = controller(m)
        onMain { c.submit("water the plant") }
        until { ui.last == "ask: Missing: which plant. Try: fern" }
        screen = "settings"
        onMain { c.submit("the fern") } // asked on "plants": not an answer here
        until { m.sentences.last() == "the fern" }
        assertFalse(c.hasPending)
    }

    @Test fun clears_after_the_timeout() {
        val m = SlowFakeMapper(mapOf("water the plant" to call("water_plant"))); val c = controller(m, pendingTimeoutMs = 100)
        pendingThen(c, m) { Thread.sleep(250) }
    }

    @Test fun clears_on_cancel() {
        val m = SlowFakeMapper(mapOf("water the plant" to call("water_plant"))); val c = controller(m)
        pendingThen(c, m) { onMain { ui.cancelQuestion!!() } }
        assertTrue("msg: Cancelled" in ui.cards)
    }

    @Test fun a_new_ask_replaces_the_old_one() {
        val m = SlowFakeMapper(mapOf("water the plant" to call("water_plant"), "buy something" to call("buy", "item" to "something")))
        val c = controller(m, pendingTimeoutMs = 30_000)
        onMain { c.submit("water the plant") }
        until { ui.last == "ask: Missing: which plant. Try: fern" }
        onMain { ui.cancelQuestion!!() } // leave the first question
        onMain { c.submit("buy something") }
        until { ui.last == "ask: Missing: what to buy, when. Try: soap today" }
        onMain { c.submit("soap today") }
        until { ui.last == "msg: Done: Buy something: item soap, when 02-12-2026" }
    }

    // ---- deadline and command ids ----
    @Test fun deadline_shows_message_and_drops_the_late_result() {
        val c = controller(SlowFakeMapper(mapOf("add a plant called fern" to (400L to MapResult.Call("add_plant", mapOf("name" to "fern"))))), deadlineMs = 100)
        val t0 = System.currentTimeMillis()
        onMain { c.submit("add a plant called fern") }
        until { ui.last == "msg: Took too long, try again" }
        assertTrue(System.currentTimeMillis() - t0 < 350)
        Thread.sleep(600)
        assertEquals("msg: Took too long, try again", ui.last)
        assertEquals(emptyList<String>(), plants)
    }

    @Test fun result_of_an_older_command_is_dropped() {
        val m = SlowFakeMapper(mapOf(
            "add a plant called fern" to (400L to MapResult.Call("add_plant", mapOf("name" to "fern"))),
            "add a plant called rose" to call("add_plant", "name" to "rose"),
        ))
        val c = controller(m)
        onMain { c.submit("add a plant called fern") }
        Thread.sleep(50)
        onMain { c.submit("add a plant called rose") }
        until { ui.last == "msg: Done: Add a plant: name rose [Undo]" }
        Thread.sleep(600)
        assertEquals(listOf("rose"), plants)
        assertEquals("msg: Done: Add a plant: name rose [Undo]", ui.last)
    }

    @Test fun collapse_drops_the_running_command() {
        val c = controller(SlowFakeMapper(mapOf("add a plant called fern" to (200L to MapResult.Call("add_plant", mapOf("name" to "fern"))))))
        onMain { c.submit("add a plant called fern") }
        onMain { c.onCollapsed() }
        Thread.sleep(500)
        assertEquals(emptyList<String>(), plants)
        assertEquals(listOf("busy: Thinking…", "clear"), ui.cards) // the busy state ends; the late result is dropped
    }

    // ---- handler contract: async end, one at a time, timeout ----
    private fun saving(c: CommandController, m: SlowFakeMapper, text: String = "x") {
        onMain { c.submit("save $text") }
        until { ui.last == "busy: Working…" && completion != null }
    }
    private fun saveMapper(vararg more: Pair<String, Pair<Long, MapResult>>) =
        SlowFakeMapper(mapOf("save x" to call("save_note", "text" to "x"), *more))

    @Test fun done_appears_only_after_the_handler_reports_success() {
        val m = saveMapper(); val c = controller(m)
        saving(c, m)
        Thread.sleep(150)
        assertTrue(c.isWorking); assertEquals("busy: Working…", ui.last)
        assertTrue(ui.cards.none { it.startsWith("msg: Done") })
        fromBackground { it.ok() }
        until { ui.last == "msg: Done: Save a note: text x [Undo]" }
        assertFalse(c.isWorking); assertTrue(c.lastResult is ExecResult.Done)
    }

    @Test fun done_from_a_background_thread_is_posted_to_the_main_thread() {
        val m = saveMapper(); val c = controller(m)
        saving(c, m)
        assertEquals(listOf(mainThread), handlerThreads) // the handler is called on the main thread
        fromBackground { it.ok() }
        until { ui.last == "msg: Done: Save a note: text x [Undo]" }
        assertEquals(mainThread, ui.thread)
    }

    @Test fun a_second_command_while_the_handler_runs_is_rejected_and_goes_back_to_the_input() {
        val m = saveMapper("add a plant called rose" to call("add_plant", "name" to "rose")); val c = controller(m)
        saving(c, m)
        onMain { c.submit("add a plant called rose") } // the bar is disabled; this is the controller's backstop
        assertEquals(listOf("busy: Still working on the last one", "input: add a plant called rose"), ui.cards.takeLast(2))
        assertEquals(listOf("save x"), m.sentences) // the mapper did not run
        assertTrue(c.isWorking); assertEquals(emptyList<String>(), plants)
        fromBackground { it.ok() }
        until { ui.last == "msg: Done: Save a note: text x [Undo]" }
    }

    @Test fun a_handler_that_never_finishes_fails_after_the_timeout_and_a_late_ok_changes_nothing() {
        val m = saveMapper("add a plant called rose" to call("add_plant", "name" to "rose")); val c = controller(m)
        val t0 = System.currentTimeMillis()
        saving(c, m)
        until { ui.last == "msg: The app did not confirm that it finished. It may still finish; check before trying again." }
        assertTrue(System.currentTimeMillis() - t0 in 250..1500)
        val r = c.lastResult
        assertTrue(r is ExecResult.Failed && r.error is TimeoutException)
        assertFalse(c.isWorking); assertEquals(null, ui.action) // no Undo after a timeout
        val cards = ui.cards.toList()
        fromBackground { it.ok() }
        Thread.sleep(150)
        assertEquals(cards, ui.cards.toList()); assertTrue(c.lastResult === r)
        onMain { c.submit("add a plant called rose") } // the busy state is over: the next command runs
        until { ui.last == "msg: Done: Add a plant: name rose [Undo]" }
    }

    @Test fun a_screen_change_during_the_handler_leaves_no_stale_state() {
        val m = saveMapper("units metric" to call("set_units", "units" to "metric")); val c = controller(m)
        saving(c, m)
        screen = "settings"; onMain { c.onScreenChanged() }
        assertEquals("busy: Working…", ui.last) // the running handler is not stopped
        fromBackground { it.ok() }
        until { ui.last == "msg: Done: Save a note: text x [Undo]" } // its result still shows
        assertFalse(c.hasPending); assertFalse(c.isWorking)
        onMain { c.submit("units metric") }
        until { ui.last == "msg: Done: Set the units: units metric" }
        assertEquals("units metric" to listOf("set_units", "save_note"), m.calls.last()) // the new screen's actions
        assertTrue(ui.cards.none { it.startsWith("confirm:") || it.startsWith("choices:") || it.startsWith("ask:") })
    }

    @Test fun a_screen_change_cancels_a_visible_confirm_card_and_its_buttons() {
        plants += "fern"
        val m = SlowFakeMapper(mapOf("delete the fern" to call("delete_plant", "name" to "fern"))); val c = controller(m)
        onMain { c.submit("delete the fern") }
        until { ui.last == "confirm: Delete a plant: name fern" }
        screen = "settings"; onMain { c.onScreenChanged() }
        assertEquals("msg: The screen changed, cancelled", ui.last)
        onMain { ui.confirm!!.first() } // a stale Confirm does nothing
        Thread.sleep(100)
        assertEquals(listOf("fern"), plants); assertEquals("msg: The screen changed, cancelled", ui.last)
    }

    @Test fun a_screen_change_cancels_a_visible_list_of_choices() {
        val m = SlowFakeMapper(mapOf("do the fern" to (0L to MapResult.Unsure(listOf("add_plant", "water_plant"))))); val c = controller(m)
        onMain { c.submit("do the fern") }
        until { ui.last == "choices: Did you mean: [Add a plant, Water a plant]" }
        screen = "settings"; onMain { c.onScreenChanged() }
        assertEquals("msg: The screen changed, cancelled", ui.last)
        onMain { ui.choices[0].second() }
        Thread.sleep(100)
        assertEquals(1, m.calls.size)
    }

    @Test fun a_confirm_pressed_after_an_unannounced_screen_change_is_cancelled() {
        plants += "fern"
        val m = SlowFakeMapper(mapOf("delete the fern" to call("delete_plant", "name" to "fern"))); val c = controller(m)
        onMain { c.submit("delete the fern") }
        until { ui.last == "confirm: Delete a plant: name fern" }
        screen = "settings" // no onScreenChanged
        onMain { ui.confirm!!.first() }
        assertEquals("msg: The screen changed, cancelled", ui.last); assertEquals(listOf("fern"), plants)
    }

    @Test fun collapse_during_a_handler_keeps_it_running_and_expand_shows_it_busy_again() {
        val m = saveMapper(); val c = controller(m)
        saving(c, m)
        onMain { c.onCollapsed() }
        assertEquals("busy: Working…", ui.last) // not cleared: the bar keeps its busy mark
        onMain { c.onExpanded() }
        assertEquals("busy: Working…", ui.last) // the card the bar dropped on collapse comes back, input disabled
        fromBackground { it.ok() }
        until { ui.last == "msg: Done: Save a note: text x [Undo]" }
    }

    @Test fun done_twice_is_ignored() {
        val m = saveMapper(); val c = controller(m)
        saving(c, m)
        fromBackground { it.ok(); it.ok(); it.fail(IllegalStateException("late")) }
        until { ui.last == "msg: Done: Save a note: text x [Undo]" }
        Thread.sleep(100)
        assertEquals(1, ui.cards.count { it.startsWith("msg:") })
    }

    @Test fun an_exception_in_handlerAsync_is_failed() {
        val c = controller(SlowFakeMapper(mapOf("crash x" to call("crash_note", "text" to "x"))))
        onMain { c.submit("crash x") }
        until { ui.last == "msg: Couldn't do that: an unexpected error in the app (IllegalStateException: boom)" } // 0.9.0
        assertTrue(c.lastResult is ExecResult.Failed); assertFalse(c.isWorking)
    }

    @Test fun an_async_undo_is_blocked_while_it_runs() {
        val m = saveMapper("add a plant called rose" to call("add_plant", "name" to "rose")); val c = controller(m)
        saving(c, m)
        fromBackground { it.ok() }
        until { ui.last == "msg: Done: Save a note: text x [Undo]" }
        val undo = ui.action!!.second
        completion = null
        onMain { undo() }
        until { ui.last == "busy: Undoing…" && completion != null }
        assertTrue(c.isWorking)
        onMain { undo() }                                // a second Undo (stale button) is rejected
        onMain { c.submit("add a plant called rose") }   // and so is a new command
        assertEquals(listOf("save x", "unsave x"), started)
        assertEquals(listOf("save x"), m.sentences)
        assertTrue(ui.cards.takeLast(3) == listOf("busy: Still working on the last one", "busy: Still working on the last one", "input: add a plant called rose"))
        fromBackground { it.ok() }
        until { ui.last == "msg: Undone" }
    }

    @Test fun a_destructive_async_handler_runs_only_after_confirm() {
        val m = SlowFakeMapper(mapOf("drop x" to call("drop_note", "text" to "x"))); val c = controller(m)
        onMain { c.submit("drop x") }
        until { ui.last == "confirm: Drop a note: text x" }
        assertEquals(null, completion)
        onMain { ui.confirm!!.first() }
        until { ui.last == "busy: Working…" && completion != null }
        fromBackground { it.ok() }
        until { ui.last == "msg: Done: Drop a note: text x" }
    }

    @Test fun cancel_is_offered_while_thinking_but_not_while_working() {
        val m = saveMapper("slow" to (400L to MapResult.Call("add_plant", mapOf("name" to "fern")))); val c = controller(m)
        onMain { c.submit("slow") }
        until { ui.last == "busy: Thinking…" }
        val cancel = ui.cancelBusy!!
        onMain { cancel() }
        assertEquals("msg: Cancelled", ui.last)
        Thread.sleep(500)
        assertEquals("msg: Cancelled", ui.last); assertEquals(emptyList<String>(), plants) // the late result is dropped
        saving(c, m)
        assertEquals(null, ui.cancelBusy)
        fromBackground { it.ok() }
    }

    // ---- the suspend adapter ----
    @Test fun suspend_handler_ends_when_the_block_returns() {
        val c = controller(SlowFakeMapper(mapOf("slow y" to call("slow_save", "text" to "y"))))
        onMain { c.submit("slow y") }
        until { ui.last == "busy: Working…" }
        until { ui.last == "msg: Done: Save slowly: text y" }
        assertEquals(listOf("suspended y"), started); assertEquals(mainThread, ui.thread)
    }

    @Test fun suspend_handler_that_throws_is_failed_and_a_cancelled_scope_too() {
        val c = controller(SlowFakeMapper(mapOf("slow bad" to call("slow_save", "text" to "bad"), "dead z" to call("dead_save", "text" to "z"))))
        onMain { c.submit("slow bad") }
        until { ui.last == "msg: Couldn't do that: an unexpected error in the app (IllegalStateException: disk full)" } // 0.9.0
        onMain { c.submit("dead z") }
        until { ui.last?.startsWith("msg: Couldn't do that:") == true && ui.cards.count { it.startsWith("msg: Couldn't") } == 2 }
        assertEquals(emptyList<String>(), started)
    }

    @Test fun default_deadline_is_11_s_one_more_than_the_model_limit() {
        assertEquals(11_000L, CommandController.DEFAULT_DEADLINE_MS)
        val c = CommandController(reg, SlowFakeMapper(emptyMap()), ui, { screen }, main, bg, timer)
        assertEquals(11_000L, c.deadlineMs)
        assertEquals(c.deadlineMs - 1_000L, `in`.gauthama.galvanizer.slm.SlmConfig("/m/base.gguf").timeLimitMs)
    }
}
