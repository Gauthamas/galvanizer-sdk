package `in`.gauthama.galvanizer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/** Core 0.8.0: Validator.field reads one answer by the field's type. Monday 2026-12-07, 14:00. */
class ValidatorFieldTest {
    private val today = LocalDate.parse("2026-12-07")
    private val now = LocalTime.of(14, 0)
    private val a = galvanizer {
        screens("m"); items("room") { listOf("Kitchen", "Main Bedroom", "Guest Bedroom") }
        action("f", "Form") {
            text("name"); number("count"); date("day"); date("born", direction = DateDirection.Past); time("at"); dateTime("due")
            duration("length"); choice("size", "small", "large", labels = mapOf("small" to "Small cup"), aliases = mapOf("large" to listOf("big")))
            item("room", "room"); handler {}
        }
    }.action("f")!!
    private fun f(field: String, answer: String, known: Map<String, String> = emptyMap(), options: List<String> = emptyList(), partial: String? = null,
                  followUp: Boolean = false) = Validator.field(a, field, answer, known, today, Locale.UK, now, options, partial, followUp)
    private fun ok(v: String) = FieldResult.Ok(v)

    @Test fun text_is_taken_as_typed() {
        assertEquals(ok("the Rao family."), f("name", "  the Rao family. "))
        assertEquals(ok("done"), f("name", "\"done\""))
        assertEquals(ok("back"), f("name", "“back”"))
        assertTrue(f("name", "  ") is FieldResult.Again)
        assertTrue(f("name", "\"\"") is FieldResult.Again)
    }

    @Test fun numbers_dates_and_durations() {
        assertEquals(ok("4"), f("count", "four"))
        assertEquals(ok("12"), f("count", "12 people"))
        assertTrue(f("count", "some") is FieldResult.Again)
        assertEquals(ok("2026-12-11"), f("day", "friday"))
        assertEquals(ok("2026-12-04"), f("born", "friday")) // a past-direction date reads the last Friday
        assertTrue(f("day", "yesterday") is FieldResult.Again)
        assertEquals(ok("5400"), f("length", "an hour and a half"))
        assertTrue(f("length", "0 minutes") is FieldResult.Again)
    }

    @Test fun times_and_date_times_with_one_follow_up() {
        assertEquals(ok("19:30"), f("at", "7:30 pm"))
        assertEquals(ok("20:00"), f("at", "20"))
        val again = f("at", "8") as FieldResult.Again
        assertEquals(listOf("08:00", "20:00"), again.options)
        assertTrue(again.followUp)
        assertEquals(ok("20:00"), f("at", "evening", options = again.options, followUp = true))
        assertTrue(f("at", "whenever", options = again.options, followUp = true) is FieldResult.Again)
        assertEquals(ok("2026-12-11T09:00"), f("due", "friday 9 am"))
        // a time alone keeps the known date
        assertEquals(ok("2026-12-11T18:00"), f("due", "6 pm", partial = "2026-12-11"))
        val d = f("due", "friday at 7") as FieldResult.Again
        assertEquals(listOf("2026-12-11T07:00", "2026-12-11T19:00"), d.options)
        assertEquals(ok("2026-12-11T19:00"), f("due", "evening", options = d.options, partial = d.partial, followUp = true))
    }

    @Test fun choices_and_items_strict_with_options() {
        assertEquals(ok("small"), f("size", "Small cup"))
        assertEquals(ok("large"), f("size", "big"))
        assertEquals(FieldResult.Again("'not big' is not one of the options", listOf("small", "large")), f("size", "not big"))
        assertEquals(FieldResult.Again("'medium' is not one of the options", listOf("small", "large")), f("size", "medium"))
        assertEquals(ok("Guest Bedroom"), f("room", "the guest bedroom"))
        assertEquals(FieldResult.Again("'bedroom' matches more than one", listOf("Main Bedroom", "Guest Bedroom")), f("room", "bedroom"))
        assertEquals(FieldResult.Again("no match for 'garage'", listOf("Kitchen", "Main Bedroom", "Guest Bedroom")), f("room", "garage"))
    }
}
