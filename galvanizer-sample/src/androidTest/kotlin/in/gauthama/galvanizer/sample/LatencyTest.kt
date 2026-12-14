package `in`.gauthama.galvanizer.sample

import android.util.Log
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Timing on the device with the real model (base.gguf in the app's files/models): per mode (prefix warm-up off / on),
 * 5 runs, each a fresh activity (the model loads again): expand -> Ready, the first command (submit -> result card),
 * then a screen change, 3 s, and a command on the new screen. Rows and medians are logged (tag GalvLat). No asserts:
 * this measures, it does not gate. The window keeps the screen on (no device setting is changed).
 */
@RunWith(AndroidJUnit4::class)
class LatencyTest {
    private lateinit var sc: ActivityScenario<PlantsActivity>
    private fun <T> ui(f: (PlantsActivity) -> T): T { var r: Any? = null; sc.onActivity { r = f(it) }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun card(): String? = ui { it.handle.bar.cardMessage }
    private fun waitFor(ms: Long, ok: (String?) -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (ok(card())) return true; Thread.sleep(10) }
        return false
    }
    private val busy = { c: String? -> c == null || c == "Thinking…" || c == "Getting ready…" }
    /** Submit -> first result card; ms, the card, and whether the command built the prefix itself. */
    private fun command(text: String): Triple<Long, String?, Boolean> {
        val t0 = System.nanoTime()
        ui { it.handle.bar.input.setText(text); it.handle.bar.input.onEditorAction(EditorInfo.IME_ACTION_SEND) }
        waitFor(20_000) { !busy(it) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        return Triple(ms, card(), ui { it.mapper.lastTiming?.prefix != null })
    }
    private fun log(s: String) = Log.i("GalvLat", s)
    private fun stats(xs: List<Long>) = xs.sorted().let { "median ${it[it.size / 2]} ms, worst ${it.last()} ms (${xs.joinToString(", ")})" }

    @Test fun latency() {
        log("| mode | run | ready ms | first command ms | built prefix | card | after screen change ms | built prefix | card |")
        for (warm in listOf(false, true)) {
            val ready = ArrayList<Long>(); val first = ArrayList<Long>(); val after = ArrayList<Long>()
            repeat(5) { run ->
                sc = ActivityScenario.launch(PlantsActivity::class.java)
                // The screen must stay on: the test sends no input, and a screen-off timeout sends the app to the background.
                ui { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                ui { it.mapper.configure(it.mapper.config.copy(warmPrefix = warm, debug = true)) }
                val t0 = System.nanoTime()
                ui { it.handle.bar.expand() }
                waitFor(30_000) { it == null && ui { a -> a.mapper.state == `in`.gauthama.galvanizer.slm.SlmState.Ready } }
                ready += (System.nanoTime() - t0) / 1_000_000
                val f = command("add a plant called rose"); first += f.first
                ui { it.show("settings") }
                Thread.sleep(3000)
                val s = command("switch to imperial units"); after += s.first
                log("| ${if (warm) "warm on" else "warm off"} | ${run + 1} | ${ready.last()} | ${f.first} | ${f.third} | ${f.second} | ${s.first} | ${s.third} | ${s.second} |")
                sc.close()
                Thread.sleep(1000)
            }
            val m = if (warm) "warm on" else "warm off"
            log("$m ready: ${stats(ready)}")
            log("$m first command after load: ${stats(first)}")
            log("$m command after a screen change: ${stats(after)}")
        }
    }
}
