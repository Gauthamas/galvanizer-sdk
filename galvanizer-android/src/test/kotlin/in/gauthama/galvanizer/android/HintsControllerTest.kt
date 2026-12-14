package `in`.gauthama.galvanizer.android

import `in`.gauthama.galvanizer.core.Hints
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.galvanizer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.concurrent.Executors
import kotlin.random.Random

/** The rotating hint (order, keeps rotating with focus, stops on typing / busy), the Try: line and the help list. */
class HintsControllerTest {
    private val reg = galvanizer {
        screens("plants", "settings")
        action("water_plant", "Mark a plant as watered") { text("name"); examples("water the plant basil at 7pm", "water fern"); availableOn("plants"); handler {} }
        action("add_plant", "Add a plant") { text("name"); examples("add a rose", "add mint"); availableOn("plants"); handler {} }
        action("delete_plant", "Delete a plant") { text("name"); availableOn("plants"); handler {} }
        action("set_units", "Set the measurement units") { choice("u", "metric", "imperial"); examples("use imperial units"); availableOn("settings"); handler {} }
    }
    private val hints = Hints(reg, Random(11))

    /** Manual timer: [tick] runs the scheduled block, as if the interval had passed. */
    private inner class Clock {
        var task: (() -> Unit)? = null
        var delays = ArrayList<Long>()
        val schedule: (Long, () -> Unit) -> () -> Unit = { ms, f -> delays += ms; task = f; { task = null } }
        fun tick() { val t = task!!; task = null; t() }
    }
    private val clock = Clock()
    private val shown = ArrayList<String?>()
    private var screen = "plants"
    private fun rotator() = HintRotator({ hints.examples(reg.available(screen)) }, 4000, clock.schedule) { shown += it }

    @Test fun rotation_follows_the_session_order_and_wraps() {
        val r = rotator()
        r.refresh()
        val order = hints.examples(reg.available("plants"))
        assertEquals(4, order.size)
        repeat(9) { clock.tick() }
        assertEquals((0..9).map { order[it % 4] }, shown) // first shown, then one per tick, from the start after the last
        assertTrue(clock.delays.all { it == 4000L })
        assertEquals(order, hints.examples(reg.available("plants"))) // not reshuffled
    }

    @Test fun stops_on_typing_and_busy_then_resumes() {
        val r = rotator()
        r.refresh(); clock.tick()
        val now = r.current
        assertTrue(r.running) // focus does not matter: an empty input keeps rotating
        r.hasText = true
        assertFalse(r.running); assertNull(clock.task)
        assertEquals(now, shown.last()) // the hint stays, it only stops changing
        r.hasText = false; r.busy = true
        assertFalse(r.running)
        r.busy = false
        assertTrue(r.running)
        clock.tick()
        assertTrue(shown.last() != now)
    }

    @Test fun the_app_can_turn_it_off_and_a_screen_change_shows_that_screens_examples() {
        val r = rotator()
        r.refresh()
        r.enabled = false
        assertFalse(r.running); assertNull(shown.last()) // the bar's own hint
        r.enabled = true
        screen = "settings"; r.refresh()
        assertEquals("use imperial units", shown.last())
        assertFalse(r.running) // a single example: nothing to rotate
    }

    @Test fun options_validate_and_off_turns_everything_off() {
        val off = HintOptions.OFF
        assertFalse(off.rotate || off.help || off.tryLine)
        assertTrue(runCatching { HintOptions(intervalMs = 10) }.isFailure)
    }

    // ---- controller: Try: line and help list ----
    private val main = Executors.newSingleThreadExecutor()
    private val bg = Executors.newCachedThreadPool()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val ui = FakeUi()
    @After fun stop() { main.shutdownNow(); bg.shutdownNow(); timer.shutdownNow() }
    private fun controller(m: SlowFakeMapper, h: Hints? = hints, tryLine: Boolean = true) =
        CommandController(reg, m, ui, { screen }, main, bg, timer, { LocalDate.parse("2026-12-04") }, 2000, 30_000, hints = h, tryLine = tryLine)
    private fun onMain(f: () -> Unit) = main.submit(f).get()
    private fun until(cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 3000
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue("timed out; cards ${ui.cards}", cond())
    }

    @Test fun no_match_gets_a_try_line_with_the_closest_examples() {
        val c = controller(SlowFakeMapper(emptyMap()))
        onMain { c.submit("add some tulips") }
        until { ui.last?.startsWith("msg: No matching") == true }
        val lines = ui.last!!.removePrefix("msg: ").split("\n")
        assertEquals("No matching action on this screen", lines[0])
        assertTrue(lines[1], lines[1].startsWith("Try: \"add "))
        val tried = Regex("\"([^\"]+)\"").findAll(lines[1]).map { it.groupValues[1] }.toList()
        assertTrue(tried.size in 1..2)
        assertTrue(tried.all { ex -> reg.available("plants").any { ex in it.examples } }) // only this screen's actions
    }

    @Test fun unsure_without_candidates_gets_a_try_line_too_from_the_session_order() {
        val c = controller(SlowFakeMapper(mapOf("hmm" to (0L to MapResult.Unsure(emptyList(), "Took too long, try again")))))
        onMain { c.submit("hmm") }
        until { ui.last?.startsWith("msg: Took too long") == true }
        assertEquals("msg: Took too long, try again\nTry: " + hints.suggest("hmm", reg.available("plants")).joinToString(" or ") { "\"$it\"" }, ui.last)
    }

    @Test fun no_try_line_without_hints_or_when_turned_off() {
        val a = controller(SlowFakeMapper(emptyMap()), h = null)
        onMain { a.submit("pizza") }
        until { ui.last == "msg: No matching action on this screen" }
        val b = controller(SlowFakeMapper(emptyMap()), tryLine = false)
        onMain { b.submit("pizza") }
        until { ui.cards.count { it == "msg: No matching action on this screen" } == 2 }
    }

    @Test fun help_lists_each_example_and_a_tap_fills_exactly_that_without_running() {
        val m = SlowFakeMapper(emptyMap())
        val c = controller(m)
        onMain { c.showHelp() }
        until { ui.last?.startsWith("choices: What you can say here:") == true }
        val labels = ui.choices.map { it.first }
        val water = hints.examples(listOf(reg.action("water_plant")!!))
        val add = hints.examples(listOf(reg.action("add_plant")!!))
        // one button per example, grouped by action in screen order; an action without examples: name and description
        assertEquals(water.map { "\"$it\"" } + add.map { "\"$it\"" } + "delete plant: Delete a plant", labels)
        for (i in labels.indices.filter { labels[it].startsWith("\"") }) { // each tap puts exactly what it shows
            onMain { ui.choices[i].second() }
            until { ui.typed == labels[i].trim('"') }
        }
        assertEquals(emptyList<String>(), m.sentences) // nothing was sent
    }

    @Test fun help_control_toggles_the_list() {
        val c = controller(SlowFakeMapper(emptyMap()))
        onMain { c.showHelp() }
        until { ui.last?.startsWith("choices: What you can say here:") == true }
        onMain { c.showHelp() } // tapped again: closed
        until { ui.last == "clear" }
        onMain { c.showHelp() } // and opens again
        until { ui.last?.startsWith("choices: What you can say here:") == true }
        onMain { c.submit("pizza") } // another card replaces the list: the next tap opens it, not closes
        until { ui.last?.startsWith("msg: No matching") == true }
        onMain { c.showHelp() }
        until { ui.last?.startsWith("choices: What you can say here:") == true }
    }

    @Test fun a_long_hint_keeps_the_next_change_waiting_until_it_has_scrolled_through() {
        val long = "water the plant basil at 7pm"
        val r = HintRotator({ hints.examples(reg.available("plants")) }, 4000, clock.schedule, showMs = { if (it == long) 9000L else 0L }) { shown += it }
        r.refresh()
        repeat(4) { clock.tick() }
        val order = hints.examples(reg.available("plants"))
        // each delay is for the hint on screen: 9 s for the long one, the normal 4 s for the others
        assertEquals(order.map { if (it == long) 9000L else 4000L }, clock.delays.take(4))
    }

    @Test fun no_example_hints_while_a_question_waits_for_its_answer() {
        val r = rotator()
        val m = SlowFakeMapper(mapOf("add a plant" to (0L to MapResult.Ask("q", "add_plant", emptyMap(), listOf("name")))))
        val c = controller(m)
        c.onPendingChange = { asking -> r.asking = asking } // as GalvanizerBar wires it (here on the test thread)
        r.refresh()
        assertTrue(r.running)
        onMain { c.submit("add a plant") }
        until { ui.last?.startsWith("ask: ") == true }
        assertTrue(r.asking); assertNull(shown.last()); assertFalse(r.running) // the bar's own hint, no rotation
        onMain { c.submit("rose") } // answered: examples again
        until { !c.hasPending }
        assertFalse(r.asking); assertTrue(shown.last() != null); assertTrue(r.running)
    }
}

