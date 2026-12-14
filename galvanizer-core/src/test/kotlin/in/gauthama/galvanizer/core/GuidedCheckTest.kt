package `in`.gauthama.galvanizer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Core 0.8.0: Galvanizer.checkAll severities and the guided rules. */
class GuidedCheckTest {
    private fun findings(block: ActionBuilder.() -> Unit) =
        Galvanizer.checkAll(galvanizer { screens("a"); action("x", "X") { examples("x"); block(); handler {} } })
    private fun ActionBuilder.req(n: Int) = repeat(n) { text("r$it") }
    private fun sev(block: ActionBuilder.() -> Unit) = findings(block).map { it.severity }

    @Test fun required_values_thresholds_for_non_guided_actions() {
        assertEquals(3, GUIDED_NOTE_AT); assertEquals(6, GUIDED_ERROR_AT)
        assertEquals(emptyList<Severity>(), sev { req(2) })
        assertEquals(listOf(Severity.NOTE), sev { req(3) })
        assertTrue(findings { req(3) }.single().message.contains("guided is recommended"))
        assertEquals(listOf(Severity.NOTE), sev { req(5) })
        assertEquals(listOf(Severity.ERROR), sev { req(6) })
        assertTrue(findings { req(6) }.single().message.contains("add guided(), or make some values optional with a default"))
        // requires edges count: 2 required + 1 edge = 3
        assertEquals(listOf(Severity.NOTE), sev { req(2); text("o", required = false); text("p", required = false); requires("o", "p") })
        // 5 required + 1 edge = 6
        assertEquals(listOf(Severity.ERROR), sev { req(5); text("o", required = false); text("p", required = false); requires("o", "p") })
    }

    @Test fun guided_actions_are_exempt_and_have_their_own_rules() {
        assertEquals(emptyList<Severity>(), sev { guided(); req(8) })
        assertEquals(listOf(Severity.NOTE), sev { guided(); req(1) })
        assertTrue(findings { guided(); req(1) }.single().message.contains("adds nothing"))
        val e = findings { guided(); req(2); text("note", required = false); date("day", required = false, default = "today"); item2() }
        assertEquals(listOf(Severity.ERROR), e.map { it.severity })
        assertTrue(e.single().message.contains("optional param 'note' needs a default or none"))
        assertEquals(emptyList<Severity>(), sev { guided(); req(2); text("note", required = false, none = "No note") })
        // the default rule is for guided actions only: Alkaa-style optional params without one stay silent
        assertEquals(emptyList<Severity>(), sev { req(1); text("note", required = false) })
        assertEquals(listOf(Severity.WARNING), sev { guided(); req(2); repeat(11) { text("o$it", required = false, none = "-") } })
    }

    private fun ActionBuilder.item2() {} // placeholder keeps the item kinds out of this registry

    @Test fun cycles_and_declarations() {
        val three = findings { listOf("a", "b", "c").forEach { text(it, required = false) }; requires("a", "b"); requires("b", "c"); requires("c", "a") }
        assertEquals(listOf("action 'x': requires form a cycle: a -> b -> c -> a"), three.filter { it.severity == Severity.ERROR }.map { it.message })
        // two-way: one message per edge, as before, now ERRORs
        val two = findings { text("a", required = false); text("b", required = false); requires("a", "b"); requires("b", "a") }
        assertEquals(listOf(Severity.ERROR, Severity.ERROR), two.filter { it.message.contains("form a cycle") }.map { it.severity })
        assertTrue(runCatching { galvanizer { screens("a"); action("x", "X") { text("a", required = true, none = "None"); handler {} } } }.isFailure)
        assertTrue(runCatching { galvanizer { screens("a"); action("x", "X") { text("a", required = false, default = "x", none = "None"); handler {} } } }.isFailure)
        // the messages of check() are unchanged
        assertEquals(Galvanizer.checkAll(galvanizer { screens("s"); action("a", "A") { handler {} } }).map { it.message },
            Galvanizer.check(galvanizer { screens("s"); action("a", "A") { handler {} } }))
    }

    @Test fun an_alkaa_style_registry_has_no_finding() {
        val reg = galvanizer {
            screens("main"); items("category") { listOf("Work") }
            action("add_task", "Add a task") {
                text("title"); dateTime("due", required = false); item("category", "category", required = false)
                choice("repeat", "never", "daily", required = false, default = "never"); requires("repeat", "due")
                examples("add a task buy milk"); handler {}
            }
        }
        assertEquals(emptyList<Finding>(), Galvanizer.checkAll(reg))
    }
}
