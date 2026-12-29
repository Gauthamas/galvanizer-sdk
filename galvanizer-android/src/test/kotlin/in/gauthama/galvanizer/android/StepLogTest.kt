package `in`.gauthama.galvanizer.android

import org.junit.Assert.assertEquals
import org.junit.Test

/** The step log can hold the user's words: release builds write nothing unless the app asks for it. */
class StepLogTest {
    private val lines = ArrayList<String>()
    private val sink: (String) -> Unit = { lines += it }

    @Test fun debuggable_build_writes_the_step_log() {
        GalvanizerBar.stepLog(sink, debuggable = true, logInRelease = false)("voice: \"spent 5000 on medicine\"")
        assertEquals(listOf("voice: \"spent 5000 on medicine\""), lines)
    }

    @Test fun release_build_writes_nothing_by_default() {
        GalvanizerBar.stepLog(sink, debuggable = false, logInRelease = false)("voice: \"spent 5000 on medicine\"")
        assertEquals(emptyList<String>(), lines)
    }

    @Test fun release_build_writes_when_the_app_asks_for_it() {
        GalvanizerBar.stepLog(sink, debuggable = false, logInRelease = true)("guided add: started")
        assertEquals(listOf("guided add: started"), lines)
    }

    @Test fun no_log_writes_nothing_in_any_build() {
        listOf(true, false).forEach { d -> GalvanizerBar.stepLog(null, debuggable = d, logInRelease = true)("x") }
        assertEquals(emptyList<String>(), lines)
    }
}
