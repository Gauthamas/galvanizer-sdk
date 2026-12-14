package `in`.gauthama.galvanizer.slm

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Load timing of base.gguf + adapter.gguf (same files as SlmDeviceTest). One instrumentation run = one new process:
 * iteration 1 is "cold" (first load in the process), 2 and 3 are "warm" (same process, after release).
 * Without root the OS file cache cannot be dropped, so cold means a new process, not an empty page cache.
 * Logs one line per iteration with tag GalvM3: "load i base_ms adapter_ms".
 */
@RunWith(AndroidJUnit4::class)
class LoadTimingTest {
    @Suppress("DEPRECATION")
    @Test fun adapter_load_cold_and_warm() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = ctx.getExternalFilesDir(null)!!
        val base = File(dir, "base.gguf"); val adapter = File(dir, "adapter.gguf")
        assumeTrue(base.exists() && adapter.exists())
        val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        val wl = pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "galv:load")
        wl.acquire(10 * 60 * 1000L)
        try {
            val e = LlamaEngine()
            for (i in 1..3) {
                val t0 = System.nanoTime()
                e.load(base.path, 4, 2048)
                val t1 = System.nanoTime()
                e.setAdapter(adapter.path)
                val t2 = System.nanoTime()
                Log.i("GalvM3", "|load $i ${"%.0f".format((t1 - t0) / 1e6)} ${"%.0f".format((t2 - t1) / 1e6)}")
                e.release()
            }
        } finally { wl.release() }
    }
}
