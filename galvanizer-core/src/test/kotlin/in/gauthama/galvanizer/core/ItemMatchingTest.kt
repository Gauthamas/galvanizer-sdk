package `in`.gauthama.galvanizer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/**
 * Core 0.8.1: a whole title beats a part of it ("buy milk" over "milk"), on every item type; an answer that matches
 * nothing is asked with the items sharing a word with it, all items only when none does. Monday 2026-12-07, 14:00.
 */
class ItemMatchingTest {
    private val today = LocalDate.parse("2026-12-07")
    private val now = LocalTime.of(14, 0)
    private val tasks = mutableListOf("call mom", "milk", "buy milk", "call the bank", "buy milk and eggs", "water the plants")
    private val categories = mutableListOf("Personal", "Work", "Shopping", "Shopping List")
    private val reg = galvanizer {
        screens("main")
        items("task") { tasks }
        items("category") { categories }
        action("complete_task", "Mark an open task as done") {
            item("task", "task", label = "task"); availableOn("main"); handler {}
        }
        action("add_task", "Add a task") {
            text("title", label = "task title"); item("category", "category", required = false); availableOn("main"); handler {}
        }
    }
    private fun complete(sentence: String, model: String) =
        Validator.validate(MapResult.Call("complete_task", mapOf("task" to model)), sentence, reg.actions, today, now = now)
    private fun done(task: String) = MapResult.Call("complete_task", mapOf("task" to task))
    private fun options(r: MapResult) = (r as MapResult.Ask).options["task"]

    // ---- a whole title beats a part of it ----

    @Test fun the_user_s_phone_case_buy_milk_is_not_milk() {
        assertEquals(done("buy milk"), complete("complete the task buy milk", "buy milk"))
        // the model gave only "milk" for a sentence that says "buy milk"
        assertEquals(done("buy milk"), complete("complete the task buy milk", "milk"))
        assertEquals(done("buy milk"), complete("complete the task buy milk", "the task buy milk"))
    }

    @Test fun nested_titles_the_longest_said_wins() {
        assertEquals(done("milk"), complete("complete the task milk", "milk"))
        assertEquals(done("buy milk and eggs"), complete("complete the task buy milk and eggs", "buy milk and eggs"))
        assertEquals(done("buy milk and eggs"), complete("complete the task buy milk and eggs", "milk"))
        assertEquals(done("buy milk and eggs"), complete("complete the task buy milk and eggs", "buy milk"))
        assertEquals(done("buy milk"), complete("check off buy milk please", "buy milk"))
    }

    @Test fun case_and_punctuation_are_ignored() {
        assertEquals(done("buy milk"), complete("Complete the task: Buy Milk!", "Buy Milk"))
        assertEquals(done("buy milk and eggs"), complete("complete BUY MILK, AND EGGS", "milk"))
    }

    @Test fun matchItems_prefers_the_whole_title_in_the_answer() {
        assertEquals(listOf("milk"), Validator.matchItems(tasks, "milk"))
        assertEquals(listOf("buy milk"), Validator.matchItems(tasks, "the buy milk one"))
        assertEquals(listOf("buy milk and eggs"), Validator.matchItems(tasks, "buy milk and eggs please"))
    }

    @Test fun two_titles_said_none_inside_the_other_are_asked_never_picked() {
        val r = complete("complete call mom and call the bank", "call mom and call the bank")
        assertTrue("$r", r is MapResult.Ask)
        assertEquals(listOf("call mom", "call the bank"), options(r))
    }

    @Test fun categories_too_shopping_list_over_shopping() {
        fun add(sentence: String, category: String) = Validator.validate(
            MapResult.Call("add_task", mapOf("title" to "buy bread", "category" to category)), sentence, reg.actions, today, now = now)
        val want = MapResult.Call("add_task", mapOf("title" to "buy bread", "category" to "Shopping List"))
        assertEquals(want, add("add a task buy bread in the shopping list category", "shopping"))
        assertEquals(want, add("add a task buy bread in the shopping list category", "shopping list"))
        assertEquals(MapResult.Call("add_task", mapOf("title" to "buy bread", "category" to "Shopping")),
            add("add a task buy bread in the shopping category", "shopping"))
    }

    @Test fun a_word_the_title_does_not_have_still_asks() {
        // 0.7.2 kept: "old milk" is not "milk"
        val r = complete("complete the task old milk", "old milk")
        assertTrue("$r", r is MapResult.Ask)
    }

    // ---- no match: the options share a word with the answer ----

    @Test fun complete_the_call_task_lists_the_call_tasks_only() {
        val r = complete("complete the call task", "call task")
        assertTrue("$r", r is MapResult.Ask)
        assertEquals(listOf("call mom", "call the bank"), options(r))
    }

    @Test fun a_word_shared_by_two_items() {
        // "buy" is in two titles; "task" (the kind) counts for none
        val r = complete("complete the buy task", "buy task")
        assertEquals(listOf("buy milk", "buy milk and eggs"), options(r))
        assertEquals(listOf("water the plants"), Validator.narrow(tasks, "water stuff", setOf("the")))
    }

    @Test fun an_answer_sharing_no_word_gets_every_item() {
        val r = complete("complete the task feed the cat", "feed the cat")
        assertEquals(tasks.toList(), options(r))
    }

    @Test fun generic_words_do_not_narrow() {
        // "the" and "task" are in every answer; they never count as a shared word
        assertEquals(tasks.toList(), Validator.narrow(tasks, "the task", setOf("the", "task")))
    }

    @Test fun guided_field_answer_that_matches_nothing_is_narrowed_too() {
        val a = reg.actions.first { it.name == "complete_task" }
        val r = Validator.field(a, "task", "the call one", emptyMap(), today, Locale.UK, now)
        assertTrue("$r", r is FieldResult.Again)
        assertEquals(listOf("call mom", "call the bank"), (r as FieldResult.Again).options)
    }
}
