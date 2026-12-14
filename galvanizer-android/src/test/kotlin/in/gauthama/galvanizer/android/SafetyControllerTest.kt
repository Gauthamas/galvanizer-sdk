package `in`.gauthama.galvanizer.android

import `in`.gauthama.galvanizer.core.Completion
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.NegationGuard
import `in`.gauthama.galvanizer.core.galvanizer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Collections
import java.util.concurrent.Executors

/** The negation guard and confirm (confirm-every-call setting, confirm() marker) in the controller. */
class SafetyControllerTest {
    private val ran = Collections.synchronizedList(ArrayList<String>())
    @Volatile private var completion: Completion? = null
    private val reg = galvanizer {
        screens("car")
        action("honk", "Honk") { handler { ran += "honk" } }
        action("lock_car", "Lock the car") { confirm(); handler { ran += "lock" } }
        action("set_temp", "Set the temperature") { number("degrees", label = "temperature", example = "21"); handler { ran += "temp ${it.number("degrees")}" } }
        action("slow_wash", "Start a wash") { handlerAsync { _, done -> ran += "wash"; completion = done } }
    }
    private val main = Executors.newSingleThreadExecutor()
    private val bg = Executors.newCachedThreadPool()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val ui = FakeUi()
    @After fun stop() { main.shutdownNow(); bg.shutdownNow(); timer.shutdownNow() }

    private fun controller(m: SlowFakeMapper, guard: NegationGuard = NegationGuard(), confirmAll: Boolean = false) =
        CommandController(reg, m, ui, { "car" }, main, bg, timer, { LocalDate.parse("2026-12-04") }, 2000, 30_000,
            guard = guard, confirmEveryCall = confirmAll)
    private fun onMain(f: () -> Unit) = main.submit(f).get()
    private fun until(ms: Long = 3000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue("timed out; cards ${ui.cards}", cond())
    }
    private fun call(a: String, vararg kv: Pair<String, String>) = 0L to MapResult.Call(a, mapOf(*kv))

    // ---- guard ----
    @Test fun guard_blocks_before_the_mapper() {
        val m = SlowFakeMapper(mapOf("don't lock the car" to call("honk"), "honk" to call("honk")))
        val c = controller(m)
        onMain { c.submit("don't lock the car") }
        until { ui.last == "msg: Please say what you want to do" }
        assertEquals(emptyList<String>(), m.sentences)
        onMain { c.submit("honk") }
        until { ui.last == "msg: Done: Honk" }
        assertEquals(listOf("honk"), m.sentences); assertEquals(listOf("honk"), ran)
    }

    @Test fun guard_off_and_extended() {
        val m = SlowFakeMapper(mapOf("don't hesitate, honk" to call("honk"), "forget it, honk" to call("honk")))
        val off = controller(m, NegationGuard.OFF)
        onMain { off.submit("don't hesitate, honk") }
        until { ui.last == "msg: Done: Honk" }
        val mine = controller(m, NegationGuard().plus(Regex("\\bforget it\\b")))
        onMain { mine.submit("forget it, honk") }
        until { ui.last == "msg: Please say what you want to do" }
        assertEquals(listOf("don't hesitate, honk"), m.sentences)
    }

    @Test fun guard_checks_the_answer_to_a_question() {
        val m = SlowFakeMapper(mapOf("set the temperature" to (0L to MapResult.Ask("q", "set_temp", emptyMap(), listOf("degrees")))))
        val c = controller(m)
        onMain { c.submit("set the temperature") }
        until { ui.last?.startsWith("ask: ") == true }
        onMain { c.submit("no, never mind") }
        until { ui.last == "msg: Please say what you want to do" }
        assertFalse(c.hasPending); assertEquals(emptyList<String>(), ran)
    }

    // ---- confirm ----
    @Test fun confirm_marker_asks_first_even_with_the_setting_off() {
        val m = SlowFakeMapper(mapOf("lock the car" to call("lock_car"), "honk" to call("honk")))
        val c = controller(m)
        onMain { c.submit("lock the car") }
        until { ui.last == "confirm: Lock the car" }
        assertEquals(emptyList<String>(), ran)
        onMain { ui.confirm!!.first() }
        until { ui.last == "msg: Done: Lock the car" }
        onMain { c.submit("honk") } // not marked: runs at once
        until { ui.last == "msg: Done: Honk" }
        assertEquals(listOf("lock", "honk"), ran)
    }

    @Test fun confirm_every_call_asks_before_every_handler() {
        val m = SlowFakeMapper(mapOf("honk" to call("honk")))
        val c = controller(m, confirmAll = true)
        assertTrue(c.confirmEveryCall)
        onMain { c.submit("honk") }
        until { ui.last == "confirm: Honk" }
        assertEquals(emptyList<String>(), ran)
        onMain { ui.confirm!!.second() }
        until { ui.last == "msg: Cancelled" }
        assertEquals(emptyList<String>(), ran)
        onMain { c.submit("honk") }
        until { ui.last == "confirm: Honk" }
        onMain { ui.confirm!!.first() }
        until { ui.last == "msg: Done: Honk" }
        assertEquals(listOf("honk"), ran)
    }

    @Test fun setting_is_off_by_default() {
        assertFalse(controller(SlowFakeMapper(emptyMap())).confirmEveryCall)
    }

    @Test fun answered_question_is_confirmed_before_it_runs() {
        val m = SlowFakeMapper(mapOf("set the temperature" to (0L to MapResult.Ask("q", "set_temp", emptyMap(), listOf("degrees")))))
        val c = controller(m, confirmAll = true)
        onMain { c.submit("set the temperature") }
        until { ui.last?.startsWith("ask: ") == true }
        onMain { c.submit("21") }
        until { ui.last == "confirm: Set the temperature: degrees 21" }
        assertFalse(c.hasPending); assertEquals(emptyList<String>(), ran)
        onMain { ui.confirm!!.first() }
        until { ui.last == "msg: Done: Set the temperature: degrees 21" }
        assertEquals(listOf("temp 21.0"), ran)
    }

    @Test fun a_new_command_while_confirm_shows_makes_the_old_confirm_stale() {
        val m = SlowFakeMapper(mapOf("lock the car" to call("lock_car"), "what" to (0L to MapResult.None)))
        val c = controller(m, confirmAll = true)
        onMain { c.submit("lock the car") }
        until { ui.last == "confirm: Lock the car" }
        val oldConfirm = ui.confirm!!.first
        onMain { c.submit("what") }
        until { ui.last == "msg: No matching action on this screen" }
        onMain { oldConfirm() }
        Thread.sleep(100)
        assertEquals(emptyList<String>(), ran)
        // a blocked sentence ends the confirm too
        onMain { c.submit("lock the car") }
        until { ui.last == "confirm: Lock the car" }
        val second = ui.confirm!!.first
        onMain { c.submit("do not lock it") }
        until { ui.last == "msg: Please say what you want to do" }
        onMain { second() }
        Thread.sleep(100)
        assertEquals(emptyList<String>(), ran)
    }

    @Test fun busy_after_confirm_rejects_new_commands_and_a_second_tap() {
        val m = SlowFakeMapper(mapOf("start a wash" to call("slow_wash"), "honk" to call("honk")))
        val c = controller(m, confirmAll = true)
        onMain { c.submit("start a wash") }
        until { ui.last == "confirm: Start a wash" }
        val confirm = ui.confirm!!.first
        onMain { confirm() }
        until { ui.last == "busy: Working…" }
        onMain { confirm() } // double tap: ignored
        onMain { c.submit("honk") }
        until { "busy: Still working on the last one" in ui.cards && ui.typed == "honk" }
        assertEquals("honk", ui.typed)
        assertEquals(listOf("wash"), ran)
        val done = completion!!
        Thread { done.ok() }.apply { start(); join() }
        until { ui.last == "msg: Done: Start a wash" }
        onMain { c.submit("honk") }
        until { ui.last == "confirm: Honk" }
        assertEquals(listOf("wash"), ran) // honk waits for its own Confirm
    }
}
