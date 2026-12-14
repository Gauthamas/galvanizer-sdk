package `in`.gauthama.galvanizer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/**
 * Core 0.6.1: an answer fills only the missing part of a date-time and keeps what the sentence gave; the clock asks
 * about a time that has already passed today. Fixed clock: Monday 2026-11-30, 14:00 (Friday = 2026-12-04).
 */
class AnswerMergeTest {
    private val today = LocalDate.parse("2026-11-30")
    private val now = LocalTime.of(14, 0)
    private val reg = galvanizer {
        screens("main")
        action("add_task", "Add a task") { text("title"); dateTime("due"); handler {} }
        action("add_note", "Add a note") { text("text"); dateTime("remind", required = false); handler {} }
        action("set_timer", "Set a timer") { duration("length"); handler {} }
        action("book", "Book a slot") { date("day"); time("at"); handler {} }
    }
    private val actions = reg.actions

    private fun first(sentence: String, values: Map<String, String>, action: String = "add_task", clock: LocalTime? = now) =
        Validator.validate(MapResult.Call(action, values), sentence, actions, today, now = clock)

    private fun ask(sentence: String, values: Map<String, String>, action: String = "add_task", clock: LocalTime? = now): MapResult.Ask =
        first(sentence, values, action, clock).also { assertTrue("expected an Ask, got $it", it is MapResult.Ask) } as MapResult.Ask

    private fun reply(a: MapResult.Ask, text: String, clock: LocalTime? = now) = Validator.answer(a, text, actions, today, now = clock)
    private fun call(title: String, due: String) = MapResult.Call("add_task", mapOf("title" to title, "due" to due))
    private val friday = mapOf("title" to "pay rent", "due" to "friday")

    // ---- the reported case and the merge rules ----

    @Test fun friday_then_at_9_am_keeps_friday() {
        val a = ask("add a task pay rent on friday", friday)
        assertEquals(mapOf("due" to "2026-12-04"), a.partial)
        assertEquals("Missing: due (a time is needed). Try: friday 9 am", a.question)
        assertEquals(call("pay rent", "2026-12-04T09:00"), reply(a, "at 9 am"))
        assertEquals(call("pay rent", "2026-12-04T09:00"), Validator.fill(a, "at 9 am", actions, today, now = now))
    }

    @Test fun friday_then_evening() {
        // "a time is needed": "evening" alone is no time -> nothing filled, dropped as before
        assertNull(reply(ask("add a task pay rent on friday", friday), "evening"))
        // "8 in the evening" is a time: friday kept
        assertEquals(call("pay rent", "2026-12-04T20:00"), reply(ask("add a task pay rent on friday", friday), "8 in the evening"))
        // the morning-or-evening question: "evening" picks the option, friday kept
        val a = ask("add a task pay rent on friday at 9", mapOf("title" to "pay rent", "due" to "friday at 9"))
        assertEquals(listOf("2026-12-04T09:00", "2026-12-04T21:00"), a.options["due"])
        assertEquals(call("pay rent", "2026-12-04T21:00"), reply(a, "evening"))
        // ... and "at 9 am" (a time-only answer) keeps friday too: this was read as today before 0.6.1
        assertEquals(call("pay rent", "2026-12-04T09:00"), reply(a, "at 9 am"))
    }

    @Test fun tomorrow_then_8_asks_morning_or_evening_once() {
        val a = ask("add a task jog tomorrow", mapOf("title" to "jog", "due" to "tomorrow"))
        val f = reply(a, "8") as MapResult.Ask
        assertTrue(f.followUp)
        assertEquals("Missing: due (8 in the morning or the evening?). Try: friday 9 am", f.question)
        assertEquals(listOf("2026-12-01T08:00", "2026-12-01T20:00"), f.options["due"])
        assertEquals(mapOf("title" to "jog"), f.values)
        assertEquals(call("jog", "2026-12-01T08:00"), reply(f, "morning"))
        assertEquals(call("jog", "2026-12-01T20:00"), reply(f, "evening"))
        assertEquals(call("jog", "2026-12-01T20:00"), reply(f, "8 pm"))
        assertNull("no second follow-up", reply(f, "8"))
        assertEquals(call("jog", "2026-12-01T08:00"), reply(a, "eight in the morning"))
        assertEquals(call("jog", "2026-12-01T20:00"), reply(a, "at 20"))
    }

    @Test fun a_full_new_date_and_time_replaces_both() {
        val a = ask("add a task pay rent on friday", friday)
        assertEquals(call("pay rent", "2026-12-05T10:00"), reply(a, "saturday at 10 am"))
        assertEquals(call("pay rent", "2026-12-02T18:30"), reply(a, "wednesday 18:30"))
    }

    @Test fun a_date_only_answer_keeps_the_time() {
        val a = ask("add a task pay rent yesterday at 9 am", mapOf("title" to "pay rent", "due" to "yesterday at 9 am"))
        assertEquals("Missing: due (a past date is not allowed here). Try: friday 9 am", a.question)
        assertEquals(mapOf("due" to "09:00"), a.partial)
        assertEquals(call("pay rent", "2026-12-03T09:00"), reply(a, "thursday"))
    }

    @Test fun an_answer_that_fills_nothing_drops_the_command() {
        val a = ask("add a task pay rent on friday", friday)
        assertNull(reply(a, "hmm"))
        assertNull(reply(a, "never mind"))
        assertNull(reply(a, "add a task buy milk")) // a new command
    }

    // ---- the clock ----

    @Test fun a_time_alone_that_has_passed_asks_about_tomorrow() {
        val a = ask("add a task stretch at 9 am", mapOf("title" to "stretch", "due" to "9 am"))
        assertEquals("Missing: due (09:00 has already passed today: tomorrow?). Try: friday 9 am", a.question)
        assertEquals(listOf("2026-12-01T09:00"), a.options["due"])
        assertEquals(mapOf("due" to "09:00"), a.partial)
        assertEquals(call("stretch", "2026-12-01T09:00"), reply(a, "yes"))
        assertEquals(call("stretch", "2026-12-01T09:00"), reply(a, "tomorrow"))
        assertEquals(call("stretch", "2026-12-04T09:00"), reply(a, "friday"))
        assertEquals(call("stretch", "2026-11-30T18:00"), reply(a, "at 6 pm"))
        assertNull(reply(a, "no"))
    }

    @Test fun today_at_a_passed_time_asks_for_another_time_and_keeps_today() {
        val a = ask("add a task stretch today at 9 am", mapOf("title" to "stretch", "due" to "today at 9 am"))
        assertEquals("Missing: due (09:00 today has already passed). Try: friday 9 am", a.question)
        assertEquals(call("stretch", "2026-11-30T18:00"), reply(a, "6 pm"))
    }

    @Test fun later_today_and_this_minute_are_fine() {
        assertEquals(call("stretch", "2026-11-30T18:00"), first("add a task stretch at 6 pm", mapOf("title" to "stretch", "due" to "6 pm")))
        assertEquals(call("stretch", "2026-11-30T14:00"), first("add a task stretch at 2 pm", mapOf("title" to "stretch", "due" to "2 pm")))
        assertEquals(call("stretch", "2026-12-01T09:00"), first("add a task stretch tomorrow at 9 am", mapOf("title" to "stretch", "due" to "tomorrow 9 am")))
    }

    @Test fun no_clock_keeps_the_old_reading() {
        assertEquals(call("stretch", "2026-11-30T09:00"), first("add a task stretch at 9 am", mapOf("title" to "stretch", "due" to "9 am"), clock = null))
    }

    @Test fun an_answered_ask_for_a_later_time_today() {
        val a = ask("add a task pay rent today", mapOf("title" to "pay rent", "due" to "today"))
        assertEquals(call("pay rent", "2026-11-30T18:00"), reply(a, "at 6 pm"))
        val f = reply(a, "at 9 am") as MapResult.Ask // passed: one follow-up, today kept
        assertEquals("Missing: due (09:00 today has already passed). Try: friday 9 am", f.question)
        assertEquals(call("pay rent", "2026-11-30T19:00"), reply(f, "7 pm"))
        assertNull(reply(f, "at 10 am")) // passed again: no second follow-up
    }

    @Test fun an_optional_date_time_said_without_a_time_is_asked_and_merged() {
        val a = ask("add a note call bank on friday", mapOf("text" to "call bank", "remind" to "friday"), action = "add_note")
        assertEquals(MapResult.Call("add_note", mapOf("text" to "call bank", "remind" to "2026-12-04T09:00")), reply(a, "9 am"))
    }

    // ---- other types have no parts to merge: checked unchanged ----

    @Test fun duration_answer_is_whole() {
        val a = ask("set a timer", emptyMap(), action = "set_timer")
        assertTrue(a.partial.isEmpty())
        assertEquals(MapResult.Call("set_timer", mapOf("length" to "5400")), reply(a, "an hour and a half"))
        assertNull(reply(a, "soon"))
    }

    @Test fun separate_date_and_time_params_fill_only_what_is_missing() {
        val a = ask("book a slot on friday", mapOf("day" to "friday"), action = "book")
        assertEquals(listOf("at"), a.missing)
        assertEquals(mapOf("day" to "2026-12-04"), a.values)
        assertEquals(MapResult.Call("book", mapOf("day" to "2026-12-04", "at" to "09:00")), reply(a, "9 am"))
    }
}
