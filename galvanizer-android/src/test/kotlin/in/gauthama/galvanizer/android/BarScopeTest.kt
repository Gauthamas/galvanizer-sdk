package `in`.gauthama.galvanizer.android

import `in`.gauthama.galvanizer.core.ActionSpec
import `in`.gauthama.galvanizer.core.ExecResult
import `in`.gauthama.galvanizer.core.Executor
import `in`.gauthama.galvanizer.core.Galvanizer
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.Mapper
import `in`.gauthama.galvanizer.core.Registry
import `in`.gauthama.galvanizer.core.fail
import `in`.gauthama.galvanizer.core.galvanizer
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 0.9.0: the bar's own scope for suspend handlers and undo, items from a flow, fail() and the failure messages. */
class BarScopeTest {
    private val mainExec = Executors.newSingleThreadExecutor()
    private val main = java.util.concurrent.Executor { r -> mainExec.execute(r) }
    private val bg = Executors.newSingleThreadExecutor()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val ui = FakeUi()
    private val ran: MutableList<String> = Collections.synchronizedList(ArrayList())

    /** Always the same call: water_plant with name = fern (the sentence says "fern"). */
    private val mapper = object : Mapper {
        override fun map(sentence: String, actions: List<ActionSpec>, today: LocalDate) = MapResult.Call("water_plant", mapOf("name" to "fern"))
    }

    @After fun stop() { mainExec.shutdownNow(); bg.shutdownNow(); timer.shutdownNow() }
    private fun controller(reg: Registry) = CommandController(reg, mapper, ui, { "main" }, main, bg, timer, { LocalDate.parse("2026-12-02") })
    private fun onMain(f: () -> Unit) = mainExec.submit(f).get()
    private fun until(ms: Long = 3000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue("timed out; cards ${ui.cards}", cond())
    }
    private lateinit var plantName: `in`.gauthama.galvanizer.core.Req<String>
    private fun water(block: `in`.gauthama.galvanizer.core.ActionBuilder.() -> Unit) = galvanizer {
        action("water_plant", "Water a plant") { plantName = text("name"); examples("water the fern"); block() }
    }

    @Test fun no_screens_and_no_scope_needed() {
        val c = controller(water { handlerSuspend { v -> ran += v.text("name") }; inverseSuspend { v -> ran += "undo ${v.text("name")}" } })
        onMain { c.submit("water the fern") }
        until { ui.last?.startsWith("msg: Done: Water a plant: name fern") == true }
        assertEquals(listOf("fern"), ran)
        onMain { ui.action!!.second() } // Undo
        until { ui.last == "msg: Undone" }
        assertEquals(listOf("fern", "undo fern"), ran)
    }

    /** 0.9.0 (user decision): a started handler runs to its end after the bar closes; its result is dropped, no card. */
    @Test fun a_handler_running_when_the_bar_closes_finishes_without_a_crash_and_its_result_is_dropped() {
        val started = CountDownLatch(1); val release = CountDownLatch(1); val finished = CountDownLatch(1)
        val crashes: MutableList<Throwable> = Collections.synchronizedList(ArrayList())
        val c = controller(water {
            handlerSuspend { v ->
                started.countDown()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { release.await(3, TimeUnit.SECONDS) } // e.g. a save
                ran += v[plantName]; finished.countDown(); 42
            }
        })
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
        onMain { c.submit("water the fern") }
        assertTrue(started.await(3, TimeUnit.SECONDS))
        onMain { c.close() }
        val cardsAtClose = ui.cards.size
        release.countDown()
        assertTrue("handler did not finish", finished.await(3, TimeUnit.SECONDS))
        onMain {}; Thread.sleep(100); onMain {}
        assertEquals(listOf("fern"), ran)
        assertEquals("no card after close", cardsAtClose, ui.cards.size)
        assertEquals(emptyList<Throwable>(), crashes)
    }

    @Test fun the_undo_receives_the_handlers_result() {
        val c = controller(water {
            handlerSuspend { v -> ran += v[plantName]; 7L }.inverseSuspend { v, id -> ran += "undo $id ${v[plantName]}" }
        })
        onMain { c.submit("water the fern") }
        until { ui.action?.first == "Undo" }
        onMain { ui.action!!.second() }
        until { ui.last == "msg: Undone" }
        assertEquals(listOf("fern", "undo 7 fern"), ran)
    }

    @Test fun fail_shows_its_message_and_other_errors_are_explained() {
        controller(water { handlerSuspend { fail("there is no plant \"fern\"") } }).let { c -> onMain { c.submit("water the fern") } }
        until { ui.last == "msg: Couldn't do that: there is no plant \"fern\"" }
        controller(water { handlerSuspend { error("boom") } }).let { c -> onMain { c.submit("water the fern") } }
        until { ui.last == "msg: Couldn't do that: an unexpected error in the app (IllegalStateException: boom)" }
    }

    @Test fun a_scope_free_handler_outside_the_bar_fails_clearly() {
        val reg = water { handlerSuspend { ran += "ran" } }
        var r: ExecResult? = null
        Executor(reg).execute(MapResult.Call("water_plant", mapOf("name" to "fern")), "main", false) { r = it }
        val e = (r as ExecResult.Failed).error
        assertTrue(e.message!!, e.message!!.contains("pass a scope"))
        assertEquals(emptyList<String>(), ran)
    }

    @Test fun items_from_a_flow_follow_it_until_the_bar_closes() {
        val flow = MutableStateFlow(listOf("fern"))
        val reg = galvanizer {
            items("plant", flow)
            action("water_plant", "Water a plant") { item("plant"); examples("water the fern"); handlerSuspend {} }
        }
        val list = (reg.action("water_plant")!!.param("plant")!!.type as `in`.gauthama.galvanizer.core.ParamType.Item).list
        assertEquals(emptyList<String>(), list()) // not collected before a bar starts it
        val c = controller(reg)
        until { list() == listOf("fern") }
        flow.value = listOf("fern", "basil")
        until { list() == listOf("fern", "basil") }
        onMain { c.close() }
        flow.value = listOf("cactus"); Thread.sleep(100)
        assertEquals(listOf("fern", "basil"), list())
    }

    @Test fun check_in_the_android_bar_warns_about_plain_handlers() {
        val reg = water { handler {}; inverse {} }
        assertEquals(emptyList<String>(), Galvanizer.check(reg))
        assertEquals(2, Galvanizer.check(reg, mainThreadHandlers = true).count { "runs it on the main thread" in it })
        assertEquals(emptyList<String>(), Galvanizer.check(water { handlerSuspend {}; inverseSuspend {} }, mainThreadHandlers = true))
    }
}
