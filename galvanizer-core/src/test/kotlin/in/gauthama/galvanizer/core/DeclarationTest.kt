package `in`.gauthama.galvanizer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.9.0: shorter declarations (optional screens, item kind = name) and safer ones (fail(), failure messages, check). */
class DeclarationTest {
    @Test fun no_screens_means_one_default_screen() {
        val reg = galvanizer { action("add_note", "Add a note") { text("text"); handler {} } }
        assertEquals(setOf(DEFAULT_SCREEN), reg.screens)
        assertEquals(listOf("add_note"), reg.available(DEFAULT_SCREEN).map { it.name })
        // availableOn still checks its screen ids
        assertTrue(runCatching { galvanizer { action("a", "A") { availableOn("inbox"); handler {} } } }.isFailure)
        // declared screens work as before
        assertEquals(setOf("inbox", "settings"), galvanizer { screens("inbox", "settings"); action("a", "A") { handler {} } }.screens)
    }

    @Test fun item_kind_defaults_to_its_name() {
        val reg = galvanizer { items("task") { listOf("buy milk") }; action("complete_task", "Complete a task") { item("task"); handler {} } }
        val p = reg.action("complete_task")!!.param("task")!!
        assertEquals(ParamType.Item("task") { emptyList() }, p.type)
        assertEquals("task", p.label)
        assertEquals(listOf("buy milk"), (p.type as ParamType.Item).list())
    }

    @Test fun fail_gives_its_message_and_others_are_explained() {
        val reg = galvanizer { action("add_note", "Add a note") { text("text"); handler { fail("the notebook is full") } } }
        val r = Executor(reg).execute(MapResult.Call("add_note", mapOf("text" to "x")), DEFAULT_SCREEN) as ExecResult.Failed
        assertTrue(r.error is ActionFailure)
        assertEquals("the notebook is full", failureMessage(r.error))
        assertEquals("an unexpected error in the app (IllegalStateException: boom)", failureMessage(IllegalStateException("boom")))
        assertEquals("an unexpected error in the app (NullPointerException)", failureMessage(NullPointerException()))
        assertEquals("it was stopped before it finished", failureMessage(java.util.concurrent.CancellationException("x")))
    }

    @Test fun check_warns_about_a_destructive_name_without_confirm() {
        fun warns(name: String, block: ActionBuilder.() -> Unit = {}) =
            Galvanizer.check(galvanizer { action(name, "X") { examples("x"); block(); handler {} } }).any { "sounds destructive" in it }
        assertTrue(warns("delete_task")); assertTrue(warns("remove_item")); assertTrue(warns("cancel_order")); assertTrue(warns("Delete"))
        assertTrue(!warns("delete_task") { destructive() }); assertTrue(!warns("cancel_order") { confirm() })
        assertTrue(!warns("add_task")); assertTrue(!warns("undelete_task")); assertTrue(!warns("complete_task"))
    }

    @Test fun plain_handlers_are_warned_only_for_the_android_bar() {
        val reg = galvanizer { action("a", "A") { examples("a"); handler {}; inverse {} } }
        assertEquals(emptyList<String>(), Galvanizer.check(reg))
        assertEquals(2, Galvanizer.check(reg, mainThreadHandlers = true).size)
    }
}
