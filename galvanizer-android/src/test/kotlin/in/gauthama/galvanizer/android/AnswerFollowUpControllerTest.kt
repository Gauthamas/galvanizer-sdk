package `in`.gauthama.galvanizer.android

import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.galvanizer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.util.Collections
import java.util.concurrent.Executors

/** Core 0.6.1 through the controller: a partial answer keeps the date, one follow-up question, the clock. */
class AnswerFollowUpControllerTest {
    private val saved = Collections.synchronizedList(ArrayList<String>())
    private val reg = galvanizer {
        screens("main")
        action("add_task", "Add a task") { text("title"); dateTime("due"); handler { saved += "${it.text("title")} ${it.dateTime("due")}" } }
    }
    private val main = Executors.newSingleThreadExecutor()
    private val bg = Executors.newCachedThreadPool()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val ui = FakeUi()
    @After fun stop() { main.shutdownNow(); bg.shutdownNow(); timer.shutdownNow() }

    // Monday 2026-11-30, 14:00 (Friday = 2026-12-04)
    private fun controller(m: SlowFakeMapper) = CommandController(reg, m, ui, { "main" }, main, bg, timer,
        { LocalDate.parse("2026-11-30") }, 2000, 30_000, now = { LocalTime.of(14, 0) })
    private fun onMain(f: () -> Unit) = main.submit(f).get()
    private fun until(ms: Long = 3000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue("timed out; cards ${ui.cards}", cond())
    }
    private fun mapper() = SlowFakeMapper(mapOf(
        "add a task pay rent on friday" to (0L to MapResult.Call("add_task", mapOf("title" to "pay rent", "due" to "friday"))),
        "add a task stretch at 9 am" to (0L to MapResult.Call("add_task", mapOf("title" to "stretch", "due" to "9 am"))),
    ))

    @Test fun friday_then_at_9_am_runs_on_friday() {
        val c = controller(mapper())
        onMain { c.submit("add a task pay rent on friday") }
        until { ui.last == "ask: Missing: due (a time is needed). Try: friday 9 am" }
        onMain { c.submit("at 9 am") }
        until { ui.last == "msg: Done: Add a task: title pay rent, due 04-12-2026 09:00" }
        assertEquals(listOf("pay rent 2026-12-04T09:00"), saved)
    }

    @Test fun friday_then_8_asks_once_more_then_evening_runs() {
        val c = controller(mapper())
        onMain { c.submit("add a task pay rent on friday") }
        until { ui.last?.startsWith("ask: Missing: due (a time is needed)") == true }
        onMain { c.submit("8") }
        until { ui.last == "ask: Missing: due (8 in the morning or the evening?). Try: friday 9 am" }
        assertTrue(c.hasPending)
        onMain { c.submit("evening") }
        until { ui.last == "msg: Done: Add a task: title pay rent, due 04-12-2026 20:00" }
        assertEquals(listOf("pay rent 2026-12-04T20:00"), saved)
    }

    @Test fun the_follow_up_is_not_asked_twice() {
        val c = controller(mapper())
        onMain { c.submit("add a task pay rent on friday") }
        until { ui.last?.startsWith("ask: Missing: due (a time is needed)") == true }
        onMain { c.submit("8") }
        until { ui.last?.startsWith("ask: Missing: due (8 in the morning") == true }
        onMain { c.submit("8") }
        until { ui.cards.takeLast(2) == listOf("msg: Could not complete that, cancelled", "input: 8") }
        assertFalse(c.hasPending); assertEquals(emptyList<String>(), saved)
    }

    @Test fun a_passed_time_asks_about_tomorrow_and_yes_runs() {
        val c = controller(mapper())
        onMain { c.submit("add a task stretch at 9 am") }
        until { ui.last == "ask: Missing: due (09:00 has already passed today: tomorrow?). Try: friday 9 am" }
        onMain { c.submit("yes") }
        until { ui.last == "msg: Done: Add a task: title stretch, due 01-12-2026 09:00" }
    }
}
