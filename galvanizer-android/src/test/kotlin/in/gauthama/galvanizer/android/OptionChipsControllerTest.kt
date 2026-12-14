package `in`.gauthama.galvanizer.android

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

/** Core 0.7.0 in the bar: an item or choice asked with options shows one button per option, plus Cancel. */
class OptionChipsControllerTest {
    private val done = Collections.synchronizedList(ArrayList<String>())
    private val rooms = mutableListOf("Kitchen", "Bedroom")
    private val reg = galvanizer {
        screens("main")
        items("room") { rooms }
        action("set_repeat", "Set the repeat") {
            choice("repeat", "never", "daily", labels = mapOf("never" to "Never", "daily" to "Every day")); examples("repeat every day")
            handler { done += "repeat ${it.choice("repeat")}" }
        }
        action("clean_room", "Clean a room") {
            item("room", "room", required = false); examples("clean the kitchen")
            handler { done += "clean ${if (it.has("room")) it.item("room") else "-"}" }
        }
    }
    private val main = Executors.newSingleThreadExecutor()
    private val bg = Executors.newCachedThreadPool()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val ui = FakeUi()

    @After fun stop() { main.shutdownNow(); bg.shutdownNow(); timer.shutdownNow() }
    private fun controller(m: Map<String, MapResult>) = CommandController(reg, object : Mapper {
        override fun map(sentence: String, actions: List<`in`.gauthama.galvanizer.core.ActionSpec>, today: LocalDate) = m[sentence] ?: MapResult.None
    }, ui, { "main" }, main, bg, timer, { LocalDate.parse("2026-12-07") })
    private fun onMain(f: () -> Unit) = main.submit(f).get()
    private fun until(cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 3000
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue("timed out; cards ${ui.cards}", cond())
    }
    private fun press(label: String) = onMain { ui.choices.first { it.first == label }.second() }

    @Test fun choice_options_are_buttons_and_never_is_not_taken_for_a_negation() {
        val c = controller(mapOf("set the repeat to sometimes" to MapResult.Call("set_repeat", mapOf("repeat" to "sometimes"))))
        onMain { c.submit("set the repeat to sometimes") }
        until { ui.last == "choices: Missing: repeat ('sometimes' is not one of them; options: Never, Every day). Try: Never [Never, Every day, Cancel]" }
        assertTrue(c.hasPending)
        press("Never")
        until { ui.last == "msg: Done: Set the repeat: repeat Never" }
        assertEquals(listOf("repeat never"), done)
        // a pressed button is stale once answered
        press("Every day")
        assertEquals(listOf("repeat never"), done)
    }

    @Test fun typed_option_skips_the_guard_other_answers_do_not() {
        val s = "set the repeat to sometimes"
        val c = controller(mapOf(s to MapResult.Call("set_repeat", mapOf("repeat" to "sometimes"))))
        val asked = "choices: Missing: repeat ('sometimes' is not one of them; options: Never, Every day). Try: Never [Never, Every day, Cancel]"
        // the option's name, label (any case, end punctuation) is an answer, not a negation
        for ((typed, n) in listOf("never" to 1, "Never." to 2, "NEVER" to 3)) {
            onMain { c.submit(s) }
            until { ui.cards.count { it == asked } == n }
            onMain { c.submit(typed) }
            until { done.size == n }
        }
        assertEquals(listOf("repeat never", "repeat never", "repeat never"), done)
        // a negation that is not exactly an option still meets the guard; nothing runs
        onMain { c.submit(s) }
        until { ui.cards.count { it == asked } == 4 }
        onMain { c.submit("never mind") }
        until { ui.last == "msg: ${`in`.gauthama.galvanizer.core.NegationGuard.REASON}" }
        assertFalse(c.hasPending)
        assertEquals(3, done.size)
    }

    @Test fun item_options_are_buttons_typing_still_answers_and_cancel_clears() {
        val c = controller(mapOf("clean the attic room" to MapResult.Call("clean_room", mapOf("room" to "attic"))))
        onMain { c.submit("clean the attic room") }
        until { ui.last == "choices: Missing: room (no match for 'attic'; options: Kitchen, Bedroom). Try: Kitchen [Kitchen, Bedroom, Cancel]" }
        onMain { c.submit("bedroom") }
        until { ui.last == "msg: Done: Clean a room: room Bedroom" }
        onMain { c.submit("clean the attic room") }
        until { ui.cards.count { it.startsWith("choices: Missing: room") } == 2 }
        press("Cancel")
        until { ui.last == "msg: Cancelled" }
        assertFalse(c.hasPending)
        assertEquals(listOf("clean Bedroom"), done)
    }
}
