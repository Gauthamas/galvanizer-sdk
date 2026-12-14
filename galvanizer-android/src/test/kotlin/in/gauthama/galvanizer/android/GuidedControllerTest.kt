package `in`.gauthama.galvanizer.android

import `in`.gauthama.galvanizer.core.ActionSpec
import `in`.gauthama.galvanizer.core.GuidedStep
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.Mapper
import `in`.gauthama.galvanizer.core.galvanizer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Core 0.8.0 in the bar: guided sessions driven by the controller. Monday 2026-12-07, 14:00. */
class GuidedControllerTest {
    /** Records the guided cards with their buttons; the other cards as FakeUi does. */
    private class GuidedUi : BarUi {
        val cards: MutableList<String> = Collections.synchronizedList(ArrayList())
        @Volatile var buttons: List<Pair<String, () -> Unit>> = emptyList()
        val last: String? get() = cards.lastOrNull()
        override fun showBusy(message: String, onCancel: (() -> Unit)?) { cards += "busy: $message" }
        override fun showMessage(message: String, action: Pair<String, () -> Unit>?) { buttons = listOfNotNull(action); cards += "msg: $message" }
        override fun showConfirm(preview: String, onConfirm: () -> Unit, onCancel: () -> Unit) { cards += "confirm: $preview" }
        override fun showChoices(prompt: String, choices: List<Pair<String, () -> Unit>>) { buttons = choices; cards += "choices: $prompt ${choices.map { it.first }}" }
        override fun showQuestion(question: String, onCancel: () -> Unit) { cards += "ask: $question" }
        override fun setInput(text: String) { cards += "input: $text" }
        override fun clearCard() { cards += "clear" }
        val said: MutableList<String> = Collections.synchronizedList(ArrayList())
        override fun showGuided(question: String, options: List<Pair<String, () -> Unit>>, controls: List<Pair<String, () -> Unit>>, announcement: String?) {
            buttons = options + controls; cards += "q: $question ${options.map { it.first }} ${controls.map { it.first }}"; announcement?.let { said += it }
        }
        override fun showSummary(title: String, lines: List<Pair<String, () -> Unit>>, onConfirm: () -> Unit, onCancel: () -> Unit, announcement: String?) {
            buttons = lines + listOf("Confirm" to onConfirm, "Cancel" to onCancel); cards += "sum: $title ${lines.map { it.first }}"; announcement?.let { said += it }
        }
    }

    private val done = Collections.synchronizedList(ArrayList<String>())
    private val plants = mutableListOf("fern", "basil")
    private val reg = galvanizer {
        screens("care", "other")
        items("plant") { plants }
        action("plan_care", "Plan care") {
            guided()
            item("plant", "plant", label = "which plant")
            choice("remind", "never", "daily", label = "reminder", labels = mapOf("never" to "Never", "daily" to "Every day"))
            date("day")
            text("note", required = false, none = "No note")
            availableOn("care")
            examples("plan care for the fern")
            handler { done += listOf(it.item("plant"), it.choice("remind"), it.date("day").toString(), if (it.has("note")) it.text("note") else "-").joinToString(" ") }
        }
    }
    private val main = Executors.newSingleThreadExecutor()
    private val bg = Executors.newCachedThreadPool()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val ui = GuidedUi()
    private val mapperCalls = AtomicInteger()
    @Volatile private var screen = "care"

    @After fun stop() { main.shutdownNow(); bg.shutdownNow(); timer.shutdownNow() }
    private fun controller(m: Map<String, MapResult>, timeoutMs: Long = 90_000, barUi: BarUi = ui) = CommandController(reg, object : Mapper {
        override fun map(sentence: String, actions: List<ActionSpec>, today: LocalDate): MapResult { mapperCalls.incrementAndGet(); return m[sentence] ?: MapResult.None }
    }, barUi, { screen }, main, bg, timer, { LocalDate.parse("2026-12-07") }, now = { LocalTime.of(14, 0) }, guidedTimeoutMs = timeoutMs)
    private fun onMain(f: () -> Unit) = main.submit(f).get()
    private fun until(ms: Long = 3000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue("timed out; cards ${ui.cards}", cond())
    }
    private fun press(label: String) = onMain { ui.buttons.first { it.first == label }.second() }
    private val start = "plan care" to MapResult.Call("plan_care", emptyMap())

    @Test fun questions_one_at_a_time_then_the_summary_and_confirm_runs_once_without_the_model() {
        val c = controller(mapOf(start))
        onMain { c.submit("plan care") }
        until { ui.last == "q: Which plant (1 of 3) [fern, basil] [Cancel]" }
        assertTrue(c.hasPending.not() && c.guidedStep is GuidedStep.Question)
        press("basil")
        until { ui.last == "q: Reminder (2 of 3) [Never, Every day] [Back, Cancel]" }
        onMain { c.submit("never") } // an option: no guard
        until { ui.last == "q: Day (3 of 3). For example: today [] [Back, Cancel]" }
        onMain { c.submit("friday") }
        until { ui.last == "sum: Plan care: check, then Confirm [Which plant: basil, Reminder: Never, Day: Fri 11 Dec, Note: No note]" }
        press("Note: No note")
        until { ui.last == "q: Note, now No note [] [Skip, Done, Cancel]" }
        onMain { c.submit("use rain water") }
        until { ui.last!!.startsWith("sum: ") && ui.last!!.contains("Note: use rain water") }
        val confirm = ui.buttons.first { it.first == "Confirm" }
        onMain { confirm.second() }
        until { ui.last!!.startsWith("msg: Done") }
        assertEquals(listOf("basil never 2026-12-11 use rain water"), done)
        assertEquals(1, mapperCalls.get())
        assertNull(c.guidedStep)
        onMain { confirm.second() } // pressed again: the session is over, nothing runs twice
        assertEquals(1, done.size)
    }

    @Test fun a_first_sentence_with_every_value_goes_straight_to_the_summary() {
        val c = controller(mapOf("plan to water the fern daily from friday" to
            MapResult.Call("plan_care", mapOf("plant" to "fern", "remind" to "daily", "day" to "friday"))))
        onMain { c.submit("plan to water the fern daily from friday") }
        until { ui.last == "sum: Plan care: check, then Confirm [Which plant: fern, Reminder: Every day, Day: Fri 11 Dec, Note: No note]" }
        press("Confirm")
        until { done.isNotEmpty() }
        assertEquals(listOf("fern daily 2026-12-11 -"), done)
    }

    @Test fun a_blocked_answer_is_no_value_and_a_required_field_is_asked_again() {
        val c = controller(mapOf(start))
        onMain { c.submit("plan care") }
        until { ui.last!!.startsWith("q: Which plant") }
        press("fern")
        until { ui.last!!.startsWith("q: Reminder") }
        onMain { c.submit("don't remind me") }
        until { ui.last == "q: The reminder is needed. Reminder (2 of 3) [Never, Every day] [Back, Cancel]" }
        onMain { c.submit("Never.") }
        until { ui.last!!.startsWith("q: Day") }
        assertEquals("never", (c.guidedSnapshot()!!.first.values["remind"]))
        // free text is taken as typed: a "do not" in a note is no negation (nothing runs before the summary shows it)
        onMain { c.submit("friday") }
        until { ui.last!!.startsWith("sum: ") }
        press("Note: No note")
        onMain { c.submit("do not water the leaves") }
        until { ui.last!!.contains("Note: do not water the leaves") }
    }

    @Test fun cancel_collapse_screen_change_and_stale_buttons() {
        val c = controller(mapOf(start))
        onMain { c.submit("plan care") }
        until { ui.last!!.startsWith("q: Which plant") }
        val stale = ui.buttons.first { it.first == "fern" }
        press("Cancel")
        until { ui.last == "msg: Cancelled" }
        assertNull(c.guidedStep)
        onMain { stale.second() } // the old card's button does nothing
        assertEquals("msg: Cancelled", ui.last)

        onMain { c.submit("plan care") }
        until { ui.last!!.startsWith("q: Which plant") }
        onMain { c.onCollapsed() }
        assertNull(c.guidedStep)
        assertEquals("clear", ui.last)

        onMain { c.submit("plan care") }
        until { ui.last!!.startsWith("q: Which plant") }
        screen = "other"; onMain { c.onScreenChanged() }
        until { ui.last == "msg: The screen changed, cancelled" }
        assertNull(c.guidedStep)
        assertFalse(c.hasPending)
    }

    @Test fun no_input_for_the_timeout_cancels_and_typing_or_a_tap_resets_it() {
        val c = controller(mapOf(start), timeoutMs = 1000)
        onMain { c.submit("plan care") }
        until { ui.last!!.startsWith("q: Which plant") }
        Thread.sleep(600); onMain { c.onInputChanged() }
        Thread.sleep(600); press("fern") // 1.2 s after start, still open
        assertTrue(c.guidedStep is GuidedStep.Question)
        Thread.sleep(600); onMain { c.onInputChanged() }
        Thread.sleep(600)
        assertTrue(c.guidedStep is GuidedStep.Question)
        until(2000) { ui.last == "msg: No answer for 1 seconds, cancelled" }
        assertNull(c.guidedStep)
    }

    @Test fun the_session_resumes_from_a_snapshot_after_rotation() {
        val c = controller(mapOf(start))
        onMain { c.submit("plan care") }
        until { ui.last!!.startsWith("q: Which plant") }
        press("basil")
        until { ui.last!!.startsWith("q: Reminder") }
        val (state, scr) = c.guidedSnapshot()!!
        val ui2 = GuidedUi()
        val c2 = controller(emptyMap(), barUi = ui2)
        onMain { c2.resumeGuided(state, scr) }
        assertEquals("q: Reminder (2 of 3) [Never, Every day] [Back, Cancel]", ui2.last)
        onMain { c2.guidedLost() }
        assertEquals("msg: The form was closed when the app restarted. Please start again.", ui2.last)
    }

    @Test fun a_bar_without_the_guided_calls_shows_options_and_controls_as_choices() {
        val plain = FakeUi()
        val c = controller(mapOf(start), barUi = plain)
        onMain { c.submit("plan care") }
        val end = System.currentTimeMillis() + 3000
        while (plain.last?.startsWith("choices:") != true && System.currentTimeMillis() < end) Thread.sleep(5)
        assertEquals("choices: Which plant (1 of 3) [fern, basil, Cancel]", plain.last)
    }

    @Test fun talkback_hears_each_question_once_with_its_progress() {
        val c = controller(mapOf(start))
        onMain { c.submit("plan care") }
        until { ui.last!!.startsWith("q: Which plant") }
        press("fern")
        until { ui.last!!.startsWith("q: Reminder") }
        onMain { c.onInputChanged() } // typing redraws nothing
        onMain { c.submit("sometimes") }
        until { ui.last!!.startsWith("q: 'sometimes'") }
        onMain { c.submit("sometimes") } // the same re-ask again: said again (a second try)
        until { ui.said.size == 4 }
        press("Never")
        until { ui.last!!.startsWith("q: Day") }
        onMain { c.submit("friday") }
        until { ui.last!!.startsWith("sum: ") }
        assertEquals(listOf("Which plant, 1 of 3, 2 options", "Reminder, 2 of 3, 2 options",
            "'sometimes' is not one of the options. Reminder, 2 of 3, 2 options", "'sometimes' is not one of the options. Reminder, 2 of 3, 2 options",
            "Day, 3 of 3. For example: today", "Summary, Plan care, 4 values. Check, then Confirm."), ui.said)
    }

    @Test fun voice_in_a_session_keeps_the_question_asks_for_alternatives_on_options_and_picks_an_option() {
        val c = controller(mapOf(start))
        assertEquals(1, c.voiceAlternatives()) // no session: one transcript, as before
        assertEquals("add a task", c.chooseVoice(listOf("add a task", "never")))
        onMain { c.submit("plan care") }
        until { ui.last!!.startsWith("q: Which plant") }
        assertEquals(3, c.voiceAlternatives())
        assertEquals("basil", c.chooseVoice(listOf("bezel", "basil", "basic")))
        assertEquals("bezel", c.chooseVoice(listOf("bezel", "bagel")))
        onMain { c.showVoiceMessage("Didn't catch that, try again") }
        assertEquals("q: Didn't catch that, try again Which plant (1 of 3) [fern, basil] [Cancel]", ui.last)
        press("basil"); press("Never")
        until { ui.last!!.startsWith("q: Day") }
        assertEquals(1, c.voiceAlternatives()) // a date: no options, one transcript
    }
}
