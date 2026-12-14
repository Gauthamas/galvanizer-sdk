package `in`.gauthama.galvanizer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/** Core 0.8.0: guided sessions. Monday 2026-12-07, 14:00. */
class GuidedSessionTest {
    private val today = LocalDate.parse("2026-12-07")
    private val now = LocalTime.of(14, 0)
    private val tables = mutableListOf("Window", "Garden", "Bar")
    private val repeatLabels = mapOf("never" to "Never", "daily" to "Every day", "weekly" to "Every week")

    private fun reg(guided: Boolean) = galvanizer {
        screens("main")
        items("table") { tables }
        action("book_table", "Book a table") {
            if (guided) guided()
            text("name", label = "name for the booking", example = "Rao")
            date("day")
            time("at", label = "time")
            number("people", label = "number of people")
            choice("area", "inside", "terrace", required = false, default = "inside", labels = mapOf("inside" to "Inside", "terrace" to "Terrace"))
            item("table", "table", required = false, none = "Any table")
            duration("stay", required = false, none = "No limit")
            text("note", required = false, none = "No note")
            examples("book a table for 4 tomorrow at 8 pm")
            handler {}
        }
        action("add_task", "Add a task") {
            if (guided) guided()
            text("title", label = "task title")
            dateTime("due", required = false, label = "due date and time", none = "No due date")
            choice("repeat", "never", "daily", "weekly", required = false, default = "never", labels = repeatLabels)
            requires("repeat", "due")
            examples("add a task buy milk")
            handler {}
        }
    }

    /** A mapper that returns a fixed result: the validator (and the guard) still run as usual. */
    private fun propose(guided: Boolean, sentence: String, result: MapResult): MapResult =
        Galvanizer(reg(guided), object : Mapper { override fun map(sentence: String, actions: List<ActionSpec>, today: LocalDate) = result },
            now = { now }, today = { today }).propose(sentence, "main")

    private fun session(first: MapResult, guided: Boolean = true): GuidedSession {
        val a = reg(guided).action((first as? MapResult.Call)?.action ?: (first as MapResult.Ask).action!!)!!
        return GuidedSession.start(a, first, { today }, { now }, Locale.UK)
    }

    private fun q(s: GuidedSession) = s.step as GuidedStep.Question
    private fun summary(s: GuidedSession) = s.step as GuidedStep.Summary

    private val full = "book a table for 4 tomorrow at 8 pm under the name Rao"
    private val fullCall = MapResult.Call("book_table", mapOf("name" to "Rao", "day" to "tomorrow", "at" to "8 pm", "people" to "4"))

    // ---- guided is a superset of single ----

    @Test fun a_first_sentence_that_fills_every_required_value_goes_to_the_summary_with_the_single_call() {
        val single = propose(false, full, fullCall)
        assertTrue(single is MapResult.Call)
        val g = propose(true, full, fullCall)
        assertEquals(single, g) // the validator does not change
        val s = session(g)
        val sum = summary(s)
        assertEquals("Book a table", sum.title)
        assertEquals(listOf("Name for the booking: Rao", "Day: Tue 8 Dec", "Time: 8:00 pm", "Number of people: 4", "Area: Inside",
            "Table: Any table", "Stay: No limit", "Note: No note"), sum.lines.map { "${it.label}: ${it.value}" })
        assertEquals(GuidedStep.Finished(single as MapResult.Call), s.confirm())

        // with a requires edge and a default: the same again
        val t = "add a task stretch every week from friday at 9 am"
        val tc = MapResult.Call("add_task", mapOf("title" to "stretch", "due" to "friday 9 am", "repeat" to "weekly"))
        val single2 = propose(false, t, tc) as MapResult.Call
        val s2 = session(propose(true, t, tc))
        assertTrue(s2.step is GuidedStep.Summary)
        assertEquals(GuidedStep.Finished(single2), s2.confirm())
    }

    @Test fun missing_required_values_are_asked_one_at_a_time_in_order_without_the_model() {
        val first = propose(true, "book a table for 4", MapResult.Call("book_table", mapOf("people" to "4")))
        assertEquals(listOf("name", "day", "at"), (first as MapResult.Ask).missing)
        val s = session(first)
        assertEquals("Name for the booking (1 of 3). For example: Rao", q(s).text)
        assertFalse(q(s).canBack); assertFalse(q(s).canSkip); assertFalse(q(s).canDone)
        s.answer("Rao")
        assertEquals("Day (2 of 3). For example: today", q(s).text)
        assertTrue(q(s).canBack)
        s.answer("friday")
        assertEquals("Time (3 of 3). For example: 7 pm", q(s).text)
        s.answer("8 pm")
        assertTrue(s.step is GuidedStep.Summary)
        assertEquals(GuidedStep.Finished(MapResult.Call("book_table",
            mapOf("name" to "Rao", "day" to "2026-12-11", "at" to "20:00", "people" to "4", "area" to "inside"))), s.confirm())
    }

    // ---- answers by type ----

    @Test fun answers_are_read_by_the_field_type() {
        val s = session(propose(true, "book a table", MapResult.Call("book_table", emptyMap())))
        s.answer("  \"the Rao family.\" ") // text as typed, outer quotes removed
        s.answer("yesterday") // a past date: asked again with the reason
        assertEquals("day", q(s).field.name)
        assertEquals("A past date is not allowed here.", q(s).note)
        s.answer("12 december")
        s.answer("8") // a bare hour asks which half, with two buttons
        assertEquals(listOf("8:00 am", "8:00 pm"), q(s).options.map { it.label })
        s.answer("in the evening")
        s.answer("four")
        assertEquals(mapOf("name" to "the Rao family.", "day" to "2026-12-12", "at" to "20:00", "people" to "4", "area" to "inside"), s.state.values)
        // optional fields from the summary: choice by label, item, duration
        s.change("area"); s.answer("Terrace")
        s.change("table"); s.answer("the garden table")
        s.change("stay"); s.answer("an hour and a half")
        assertEquals(listOf("Area: Terrace", "Table: Garden", "Stay: 1 h 30 min"), summary(s).lines.filter { it.set && it.field in setOf("area", "table", "stay") }
            .map { "${it.label}: ${it.value}" })
    }

    @Test fun a_choice_or_item_that_matches_nothing_is_asked_again_with_options_and_never_created() {
        val s = session(propose(true, full, fullCall))
        s.change("area")
        s.answer("not terrace") // modifier: no loose match
        assertEquals("'not terrace' is not one of the options.", q(s).note)
        assertEquals(listOf("Inside", "Terrace"), q(s).options.map { it.label })
        assertTrue(s.isOption("terrace")); assertFalse(s.isOption("not terrace"))
        s.pick("terrace")
        s.change("table")
        s.answer("rooftop")
        assertEquals("No match for 'rooftop'.", q(s).note)
        assertEquals(listOf("Window", "Garden", "Bar"), q(s).options.map { it.value })
        s.answer("Bar")
        assertEquals("Bar", s.state.values["table"])
        assertEquals(listOf("Window", "Garden", "Bar"), tables)
    }

    @Test fun a_date_time_answer_keeps_the_known_date_and_a_follow_up_settles_it() {
        val first = propose(true, "add a task stretch every week from friday", MapResult.Call("add_task", mapOf("title" to "stretch", "due" to "friday", "repeat" to "weekly")))
        val s = session(first)
        assertEquals("due", q(s).field.name)
        s.answer("at 7")
        assertEquals(2, q(s).options.size)
        s.answer("evening")
        assertEquals("2026-12-11T19:00", s.state.values["due"])
        assertTrue(s.step is GuidedStep.Summary)
    }

    // ---- retries, refusals, controls ----

    @Test fun an_unreadable_answer_is_asked_again_twice_then_optional_keeps_its_default_and_required_cancels() {
        val s = session(propose(true, full, fullCall))
        s.change("area")
        repeat(2) { s.answer("purple"); assertEquals("area", q(s).field.name) }
        s.answer("purple")
        assertEquals("Could not read the area; kept Inside.", summary(s).note)
        assertEquals("inside", s.state.values["area"])

        val r = session(propose(true, "book a table", MapResult.Call("book_table", emptyMap())))
        r.answer("Rao")
        repeat(2) { r.answer("blah"); assertEquals("day", q(r).field.name) }
        assertEquals(GuidedStep.Cancelled("Could not read the day; cancelled."), r.answer("blah"))
    }

    @Test fun a_refusal_skips_an_optional_field_and_asks_a_required_one_again() {
        val s = session(propose(true, "book a table", MapResult.Call("book_table", emptyMap())))
        s.answer("no")
        assertEquals("The name for the booking is needed.", q(s).note)
        val s2 = session(propose(true, full, fullCall))
        s2.change("note"); s2.answer("window seat please")
        s2.change("note"); s2.answer("no")
        assertNull(s2.state.values["note"])
        assertEquals("No note", summary(s2).lines.single { it.field == "note" }.value)
    }

    @Test fun controls_back_skip_done_change_cancel() {
        val s = session(propose(true, "book a table", MapResult.Call("book_table", emptyMap())))
        s.back()
        assertEquals("This is the first question.", q(s).note)
        s.answer("skip")
        assertEquals("The name for the booking is needed; it cannot be skipped.", q(s).note)
        s.answer("done")
        assertEquals("Still needed: name for the booking, day, time, number of people.", q(s).note)
        s.answer("Rao"); s.answer("friday")
        s.answer("back") // to the day, which keeps its value until answered
        assertEquals("day", q(s).field.name)
        assertEquals("Day, now Fri 11 Dec", q(s).text.substringBefore("."))
        s.answer("saturday")
        assertEquals("at", q(s).field.name) // on to the next missing field
        s.answer("8 pm"); s.answer("2")
        assertTrue(s.step is GuidedStep.Summary)
        s.answer("change number of people")
        assertEquals("Number of people, now 2. For example: 2", q(s).text)
        assertTrue(q(s).canDone)
        s.answer("done")
        assertTrue(s.step is GuidedStep.Summary)
        s.change("note"); s.answer("skip")
        assertTrue(s.step is GuidedStep.Summary)
        s.answer("hello")
        assertEquals("Tap a line to change it, or Confirm.", summary(s).note)
        assertEquals(GuidedStep.Cancelled("Cancelled"), s.answer("Cancel."))
    }

    @Test fun control_words_in_quotes_and_answers_for_another_field_are_plain_answers() {
        val s = session(propose(true, "book a table", MapResult.Call("book_table", emptyMap())))
        s.answer("\"done\"")
        assertEquals("done", s.state.values["name"])
        s.answer("4 people") // a number for the day field: not moved to people, asked again
        assertEquals("day", q(s).field.name)
        assertNull(s.state.values["people"])
    }

    @Test fun an_optional_field_the_first_sentence_could_not_settle_is_asked_and_a_requires_parent_too() {
        val first = propose(true, "$full at the rooftop table", MapResult.Call("book_table", fullCall.values + ("table" to "rooftop")))
        val s = session(first)
        assertEquals("table", q(s).field.name)
        assertTrue(q(s).note!!.startsWith("no match for 'rooftop'"))
        assertTrue(q(s).canSkip)
        s.answer("skip")
        assertTrue(s.step is GuidedStep.Summary)

        val t = session(propose(true, "add a task stretch every week", MapResult.Call("add_task", mapOf("title" to "stretch", "repeat" to "weekly"))))
        assertEquals("due", q(t).field.name)
        assertEquals("needed for the repeat", q(t).note) // the validator's note is kept
        t.answer("friday 9 am")
        assertTrue(t.step is GuidedStep.Summary)
        // the repeat set from the summary asks the due date it needs
        val u = session(propose(true, "add a task stretch", MapResult.Call("add_task", mapOf("title" to "stretch"))))
        u.change("repeat"); u.answer("every day")
        assertEquals("due", q(u).field.name)
    }

    @Test fun the_state_restores_after_rotation() {
        val s = session(propose(true, "book a table", MapResult.Call("book_table", emptyMap())))
        s.answer("Rao"); s.answer("8")
        val a = reg(true).action("book_table")!!
        val r = assertNotNullAnd(GuidedSession.restore(a, s.state, { today }, { now }, Locale.UK))
        assertEquals(s.step, r.step)
        r.answer("friday")
        assertEquals("at", q(r).field.name)
        assertNull(GuidedSession.restore(a, s.state.copy(current = "nope")))
    }

    private fun <T> assertNotNullAnd(v: T?): T { assertNotNull(v); return v!! }
}
