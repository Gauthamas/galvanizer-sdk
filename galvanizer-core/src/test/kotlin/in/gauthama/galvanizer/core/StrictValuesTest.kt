package `in`.gauthama.galvanizer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/** Core 0.6.1: "?" for every type, sentence-first numbers, no date fallback to the model. Monday 2026-11-30, 14:00. */
class StrictValuesTest {
    private val today = LocalDate.parse("2026-11-30")
    private val now = LocalTime.of(14, 0)
    private val plants = listOf("fern", "basil")
    private val reg = galvanizer {
        screens("main")
        items("plant") { plants }
        action("every_type", "One param of every type") {
            text("t"); number("n"); choice("c", "red", "blue"); item("i", "plant"); date("d"); time("tm"); dateTime("dt"); duration("du"); handler {}
        }
        action("set_volume", "Set the volume") { number("level"); handler {} }
        action("count_items", "Count items") { number("count"); handler {} }
        action("set_timer_minutes", "Set a timer in minutes") { number("minutes"); handler {} }
        action("buy_fruit", "Buy fruit") { number("apples"); number("pears"); handler {} }
        action("water", "Water a plant") { item("plant", "plant"); date("when"); handler {} }
        action("water_opt", "Water a plant, maybe on a date") { item("plant", "plant"); date("when", required = false); handler {} }
        action("water_def", "Water a plant (default today)") { item("plant", "plant"); date("when", required = false, default = "today"); handler {} }
    }
    private val actions = reg.actions
    private fun v(sentence: String, action: String, vararg kv: Pair<String, String>) =
        Validator.validate(MapResult.Call(action, mapOf(*kv)), sentence, actions, today, now = now)
    private fun call(action: String, vararg kv: Pair<String, String>) = MapResult.Call(action, mapOf(*kv))

    // ---- key=? for every type: an Ask, never a crash ----

    private val keys = listOf("t", "n", "c", "i", "d", "tm", "dt", "du")

    @Test fun question_mark_for_every_type_is_asked_never_a_crash() {
        for (k in keys) {
            val sentences = listOf("do the thing", "do the thing with ?", "?", "")
            for (s in sentences) {
                val viaCall = runCatching { v(s, "every_type", k to "?") }.getOrElse { throw AssertionError("call $k='?' on '$s' threw $it") }
                assertTrue("call $k='?' on '$s': $viaCall", viaCall is MapResult.Ask && k in viaCall.missing)
                val viaAsk = runCatching {
                    Validator.validate(MapResult.Ask("?", "every_type", emptyMap(), listOf(k)), s, actions, today, now = now)
                }.getOrElse { throw AssertionError("ask $k on '$s' threw $it") }
                assertTrue("ask $k on '$s': $viaAsk", viaAsk is MapResult.Ask && k in viaAsk.missing)
            }
        }
        // every key "?" at once, and an answer of "?" to it
        val all = v("do the thing", "every_type", *keys.map { it to "?" }.toTypedArray()) as MapResult.Ask
        assertEquals(keys, all.missing)
        assertNull(Validator.answer(all, "?", actions, today, now = now))
        assertNull(Validator.answer(all, "", actions, today, now = now))
    }

    // ---- numbers, sentence first ----

    @Test fun ninety_is_90_whatever_the_model_said() {
        assertEquals(call("set_volume", "level" to "90"), v("set the volume to ninety", "set_volume", "level" to "ninety"))
        assertEquals(call("set_volume", "level" to "90"), v("set the volume to ninety", "set_volume", "level" to "90"))
        assertEquals(call("set_volume", "level" to "90"), v("set the volume to ninety", "set_volume", "level" to "9")) // model wrong
        assertEquals(call("set_volume", "level" to "25"), v("set the volume to twenty five", "set_volume", "level" to "25"))
        assertEquals(call("set_volume", "level" to "1000"), v("set the volume to 1,000", "set_volume", "level" to "1000"))
    }

    @Test fun for_an_hour_is_60_only_when_minutes_are_declared() {
        assertEquals(call("set_timer_minutes", "minutes" to "60"), v("set a timer for an hour", "set_timer_minutes", "minutes" to "60"))
        assertEquals(call("set_timer_minutes", "minutes" to "90"), v("set a timer for an hour and a half", "set_timer_minutes", "minutes" to "90"))
        assertTrue(v("count for an hour", "count_items", "count" to "60") is MapResult.Ask)
        assertTrue(v("set the volume for an hour", "set_volume", "level" to "1") is MapResult.Ask)
    }

    @Test fun a_number_not_in_the_sentence_is_asked() {
        assertTrue(v("set the volume", "set_volume", "level" to "50") is MapResult.Ask)
        assertTrue(v("set the volume at 9 pm", "set_volume", "level" to "9") is MapResult.Ask) // 9 is a time of day
        assertTrue(v("set the volume on the 5th", "set_volume", "level" to "5") is MapResult.Ask) // 5 is a date
        assertTrue(v("set the volume", "set_volume") is MapResult.Ask)
    }

    @Test fun two_number_params_take_the_model_s_pick_of_the_sentence_numbers() {
        assertEquals(call("buy_fruit", "apples" to "2", "pears" to "3"), v("buy 2 apples and 3 pears", "buy_fruit", "apples" to "2", "pears" to "3"))
        assertEquals(call("buy_fruit", "apples" to "3", "pears" to "2"), v("buy 2 pears and 3 apples", "buy_fruit", "apples" to "3", "pears" to "2"))
        // a value in neither place: with two number params the sentence's numbers are not guessed
        val r = v("buy 2 apples and 3 pears", "buy_fruit", "apples" to "2", "pears" to "5")
        assertTrue("$r", r is MapResult.Ask && (r as MapResult.Ask).missing == listOf("pears"))
    }

    // ---- dates: no fallback to the model ----

    @Test fun no_date_words_means_ask_if_required_and_empty_if_optional() {
        assertTrue(v("water the fern", "water", "plant" to "fern", "when" to "today") is MapResult.Ask)
        assertTrue(v("water the fern", "water", "plant" to "fern", "when" to "2026-12-02") is MapResult.Ask)
        assertEquals(call("water_opt", "plant" to "fern"), v("water the fern", "water_opt", "plant" to "fern", "when" to "tomorrow"))
        // a declared default still applies
        assertEquals(call("water_def", "plant" to "fern", "when" to "2026-11-30"), v("water the fern", "water_def", "plant" to "fern", "when" to "friday"))
        // date words in the sentence: read from the sentence
        assertEquals(call("water", "plant" to "fern", "when" to "2026-12-04"), v("water the fern on friday", "water", "plant" to "fern", "when" to "friday"))
    }
}
