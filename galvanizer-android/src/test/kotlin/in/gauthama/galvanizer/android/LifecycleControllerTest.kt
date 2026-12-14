package `in`.gauthama.galvanizer.android

import `in`.gauthama.galvanizer.core.galvanizer
import `in`.gauthama.galvanizer.slm.Completion
import `in`.gauthama.galvanizer.slm.LlmEngine
import `in`.gauthama.galvanizer.slm.SlmConfig
import `in`.gauthama.galvanizer.slm.SlmMapper
import `in`.gauthama.galvanizer.slm.SlmState
import `in`.gauthama.galvanizer.slm.Step
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Collections
import java.util.concurrent.Executors

/** A model that loads at once and answers every sentence with the same text. */
private class InstantEngine(private val answer: String) : LlmEngine {
    @Volatile override var loaded = false
    @Volatile var loads = 0
    override fun formatTag(modelPath: String): String? = null
    override fun load(modelPath: String, threads: Int, nCtx: Int) { loads++; loaded = true }
    override fun setAdapter(path: String?) {}
    override fun prefill(prefix: String, grammar: String) = Step(10, 1.0)
    override fun complete(suffix: String, maxTokens: Int) = Completion(answer, Step(5, 1.0), Step(5, 1.0))
    override fun cancel() {}
    override fun release() { loaded = false }
}

/**
 * 0.8.1: the bar and the model's lifecycle. The emulator run crashed the app on the main thread: the test closed the
 * model while a command was still queued; that command loaded the model again, its Ready callback (installed by
 * onExpanded) called warm(), and warm() scheduled on the closed model's stopped thread (RejectedExecutionException).
 */
class LifecycleControllerTest {
    private val reg = galvanizer {
        screens("plants")
        action("water_plant", "Water a plant") { text("name", label = "which plant", example = "fern"); availableOn("plants"); handler {} }
    }
    private val crashes: MutableList<Throwable> = Collections.synchronizedList(ArrayList())
    private val mainExec = Executors.newSingleThreadExecutor()
    /** The main thread: an exception here is a crash of the app. */
    private val main = java.util.concurrent.Executor { r -> mainExec.execute { try { r.run() } catch (t: Throwable) { crashes += t } } }
    private val bg = Executors.newSingleThreadExecutor()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val ui = FakeUi()
    private val engine = InstantEngine("water_plant|name=fern")
    private val mapper = SlmMapper(SlmConfig("/models/m.gguf").copy(warmDelayMs = 0), engine, log = {})
    private val logs: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val c = CommandController(reg, mapper, ui, { "plants" }, main, bg, timer, { LocalDate.parse("2026-12-02") }, log = { logs += it })

    @After fun stop() { mainExec.shutdownNow(); bg.shutdownNow(); timer.shutdownNow() }
    private fun onMain(f: () -> Unit) = mainExec.submit(f).get()
    private fun until(ms: Long = 3000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue("timed out; cards ${ui.cards}; crashes $crashes", cond())
    }
    /** Lets every queued task of the main thread and the command thread run. */
    private fun settle() { repeat(3) { bg.submit {}.get(); onMain {}; Thread.sleep(50) } }

    private fun expandAndLoad() {
        onMain { c.onExpanded() }
        until { mapper.state == SlmState.Ready && ui.last == "clear" }
    }

    /** The emulator crash: the host closes the model (the test's @After, an activity's onDestroy) while a command waits. */
    @Test fun a_command_queued_when_the_host_closes_the_model_does_not_crash_the_main_thread() {
        expandAndLoad()
        val gate = java.util.concurrent.CountDownLatch(1)
        bg.execute { gate.await() } // the command thread is busy: the next command waits in its queue
        onMain { c.submit("water the fern") }
        mapper.close()
        gate.countDown()
        settle()
        assertEquals(emptyList<Throwable>(), crashes)
    }

    @Test fun after_close_the_controller_does_not_use_the_model() {
        expandAndLoad()
        onMain { c.close() }
        mapper.close()
        val loads = engine.loads
        onMain { c.onExpanded(); c.onScreenChanged(); c.submit("water the fern") }
        settle()
        assertEquals(emptyList<Throwable>(), crashes)
        assertEquals("the model is not loaded again", loads, engine.loads)
        assertFalse(engine.loaded)
    }

    @Test fun a_result_arriving_after_close_is_dropped() {
        expandAndLoad()
        val gate = java.util.concurrent.CountDownLatch(1)
        bg.execute { gate.await() }
        onMain { c.submit("water the fern") }
        onMain { c.close() }
        val cards = ui.cards.size
        gate.countDown()
        settle()
        assertEquals(emptyList<Throwable>(), crashes)
        assertEquals("no card after close: ${ui.cards}", cards, ui.cards.size)
    }

    @Test fun close_is_idempotent_and_collapse_after_close_is_safe() {
        expandAndLoad()
        onMain { c.close(); c.close(); c.onCollapsed(); c.onExpanded() }
        settle()
        assertEquals(emptyList<Throwable>(), crashes)
    }
}
