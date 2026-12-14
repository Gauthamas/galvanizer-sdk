package `in`.gauthama.galvanizer.sample

import `in`.gauthama.galvanizer.core.Galvanizer
import org.junit.Assert.assertEquals
import org.junit.Test

/** No device and no model: the checks GalvanizerBar.attach runs, here as a JVM test. */
class ActionsTest {
    @Test fun no_setup_findings() {
        // Galvanizer.checkAll: mainThreadHandlers = true checks as the Android bar does
        val findings = Galvanizer.checkAll(plantsRegistry {}, mainThreadHandlers = true)
        assertEquals(emptyList<String>(), findings.map { "${it.severity} ${it.action}: ${it.message}" })
    }
}
