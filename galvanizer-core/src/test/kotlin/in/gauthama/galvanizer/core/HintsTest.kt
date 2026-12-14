package `in`.gauthama.galvanizer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class HintsTest {
    private val reg = galvanizer {
        screens("plants", "settings")
        action("water_plant", "Mark a plant as watered") { text("name"); examples("water the plant basil at 7pm", "water fern"); availableOn("plants"); handler {} }
        action("add_plant", "Add a plant") { text("name"); examples("add a rose"); availableOn("plants"); handler {} }
        action("delete_plant", "Delete a plant") { text("name"); availableOn("plants"); handler {} }
        action("set_units", "Set the measurement units") { choice("u", "metric", "imperial"); examples("use imperial units"); availableOn("settings"); handler {} }
    }

    @Test fun examples_are_kept_in_order_and_trimmed() {
        assertEquals(listOf("water the plant basil at 7pm", "water fern"), reg.action("water_plant")!!.examples)
        assertEquals(emptyList<String>(), reg.action("delete_plant")!!.examples)
        val r = galvanizer { screens("s"); action("a", "A") { examples("  say hello  "); examples("and bye"); handler {} } }
        assertEquals(listOf("say hello", "and bye"), r.action("a")!!.examples)
    }

    @Test fun each_example_must_be_a_non_empty_sentence() {
        for (bad in listOf("", "   ", "123", "?!")) assertThrows(bad, IllegalArgumentException::class.java) {
            galvanizer { screens("s"); action("a", "A") { examples("ok then", bad); handler {} } }
        }
        reg.actions.flatMap { it.examples }.forEach { assertTrue(it, it.isNotBlank() && it.any(Char::isLetter) && it == it.trim()) }
    }

    @Test fun check_warns_for_each_action_without_examples() {
        assertEquals(listOf(
            "action 'delete_plant' sounds destructive ('delete') but has neither destructive() nor confirm(): add one so the bar asks before it runs", // 0.9.0
            "action 'delete_plant' has no examples: add examples(\"...\") so the bar can show users what to say"), Galvanizer.check(reg))
        assertEquals(emptyList<String>(), Galvanizer.check(galvanizer { screens("s"); action("a", "A") { examples("do a"); handler {} } }))
    }

    @Test fun shuffled_once_and_filtered_by_screen() {
        val h = Hints(reg, Random(7))
        assertEquals(4, h.order.size)
        assertEquals(h.order.map { it.second }.toSet(), reg.actions.flatMap { it.examples }.toSet())
        val plants = h.examples(reg.available("plants"))
        assertEquals(plants, h.examples(reg.available("plants"))) // the same order every time
        assertEquals(h.order.map { it.second }.filter { it != "use imperial units" }, plants)
        assertEquals(listOf("use imperial units"), h.examples(reg.available("settings")))
        // another session may get another order, from the same examples
        val orders = (1..20).map { Hints(reg, Random(it)).order }.toSet()
        assertTrue(orders.size > 1)
    }

    @Test fun suggest_picks_the_closest_actions_first() {
        val h = Hints(reg, Random(3))
        val plants = reg.available("plants")
        assertEquals("add a rose", h.suggest("add tulips please", plants).first())
        val w = h.suggest("give the fern some water", plants)
        assertTrue(w.toString(), w.first() in reg.action("water_plant")!!.examples)
        assertEquals(1, h.suggest("water the fern", plants, n = 1).size)
    }

    @Test fun suggest_without_overlap_uses_the_session_order_one_per_action() {
        val h = Hints(reg, Random(5))
        val plants = reg.available("plants")
        val s = h.suggest("order a pizza", plants)
        assertEquals(2, s.size)
        val actionsOf = s.map { ex -> plants.first { ex in it.examples }.name }
        assertNotEquals(actionsOf[0], actionsOf[1])
        assertEquals(h.examples(plants).first(), s.first())
        assertEquals(emptyList<String>(), h.suggest("anything", reg.available("plants").filter { it.name == "delete_plant" }))
    }
}
