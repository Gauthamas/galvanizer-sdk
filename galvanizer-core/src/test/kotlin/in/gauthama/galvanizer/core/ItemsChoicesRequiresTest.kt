package `in`.gauthama.galvanizer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/** Core 0.7.0: items and choices ask with options, choice labels and aliases, text without used spans, requires. Monday 2026-12-07, 14:00. */
class ItemsChoicesRequiresTest {
    private val today = LocalDate.parse("2026-12-07")
    private val now = LocalTime.of(14, 0)
    private val categories = mutableListOf("Personal", "Work", "Shopping List")
    private val repeatLabels = mapOf("never" to "Never", "hourly" to "Every hour", "daily" to "Every day", "weekly" to "Every week",
        "monthly" to "Every month", "yearly" to "Every year")
    private val reg = galvanizer {
        screens("main")
        items("category") { categories }
        action("add_task", "Add a task") {
            text("title", label = "task title")
            dateTime("due", required = false, label = "due date and time")
            item("category", "category", required = false)
            choice("repeat", "never", "hourly", "daily", "weekly", "monthly", "yearly", required = false, default = "never", labels = repeatLabels)
            requires("repeat", "due")
            examples("add a task buy milk")
            handler {}
        }
    }
    private val actions = reg.actions
    private fun v(sentence: String, vararg kv: Pair<String, String>) =
        Validator.validate(MapResult.Call("add_task", mapOf(*kv)), sentence, actions, today, now = now)
    private fun call(vararg kv: Pair<String, String>) = MapResult.Call("add_task", mapOf(*kv))
    private fun answer(ask: MapResult, text: String) = Validator.answer(ask as MapResult.Ask, text, actions, today, now = now)

    // ---- items ----

    @Test fun unmatched_item_the_model_named_asks_with_every_current_item() {
        val r = v("add a task book the hotel in the travel category", "title" to "book the hotel", "category" to "travel")
        assertEquals(MapResult.Ask("Missing: category (no match for 'travel'; options: Personal, Work, Shopping List). Try: Personal",
            "add_task", mapOf("title" to "book the hotel", "repeat" to "never"), listOf("category"),
            mapOf("category" to listOf("Personal", "Work", "Shopping List"))), r)
        assertEquals(call("title" to "book the hotel", "category" to "Work", "repeat" to "never"), answer(r, "Work"))
        assertNull(answer(r, "Travel")) // never a new item
        assertEquals(3, categories.size)
    }

    @Test fun item_said_with_its_kind_is_read_when_the_model_left_it_out() {
        assertEquals(call("title" to "file the report", "category" to "Work", "repeat" to "never"),
            v("add a task file the report in the work category", "title" to "file the report"))
        assertEquals(call("title" to "file the report", "category" to "Work", "repeat" to "never"),
            v("add a task file the report in category work", "title" to "file the report"))
        val r = v("add a task book the hotel in the travel category", "title" to "book the hotel")
        assertTrue("$r", r is MapResult.Ask && r.missing == listOf("category") && r.options["category"] == categories)
        // the kind word alone names nothing
        assertEquals(call("title" to "sort the categories", "repeat" to "never"), v("add a task sort the categories", "title" to "sort the categories"))
    }

    @Test fun model_item_values_inside_a_date_a_choice_or_the_title_are_ignored() {
        assertEquals(call("title" to "pay rent", "due" to "2026-12-11T09:00", "repeat" to "never"),
            v("add a task pay rent on friday at 9 am", "title" to "pay rent", "category" to "friday"))
        assertEquals(call("title" to "call the dentist", "due" to "2026-12-08T10:00", "repeat" to "never"),
            v("add task call the dentist tomorrow at 10 am", "title" to "call the dentist", "category" to "call the dentist"))
        assertEquals(call("title" to "water the garden", "due" to "2026-12-11T18:00", "repeat" to "never"),
            v("new task water the garden on friday at 6 pm", "title" to "water the garden", "category" to "garden"))
    }

    @Test fun a_word_shared_by_two_items_asks_with_both() {
        categories += "Wish List"
        val r = v("add a task buy socks in the list category", "title" to "buy socks", "category" to "list")
        assertTrue("$r", r is MapResult.Ask && r.options["category"] == listOf("Shopping List", "Wish List"))
        assertEquals(call("title" to "buy socks", "category" to "Wish List", "repeat" to "never"), answer(r, "Wish List"))
    }

    @Test fun no_items_at_all_drops_an_optional_item() {
        categories.clear()
        assertEquals(call("title" to "book the hotel", "repeat" to "never"),
            v("add a task book the hotel in the travel category", "title" to "book the hotel", "category" to "travel"))
    }

    // ---- choices ----

    @Test fun labels_and_aliases_match_and_the_sentence_is_read_when_the_model_word_differs() {
        val s = "add a task send the report tomorrow at 9 am in the work category, repeat every week"
        val want = call("title" to "send the report", "due" to "2026-12-08T09:00", "category" to "Work", "repeat" to "weekly")
        assertEquals(want, v(s, "title" to "send the report", "category" to "work", "repeat" to "week")) // the Alkaa run's model value
        assertEquals(want, v(s, "title" to "send the report", "category" to "work", "repeat" to "weekly"))
        assertEquals(want, v(s, "title" to "send the report", "category" to "work", "repeat" to "Every week"))
        assertEquals(want, v(s, "title" to "send the report", "category" to "work")) // the model gave none
        assertEquals("Add a task: title send the report, due 08-12-2026 09:00, category Work, repeat Every week",
            Executor(reg).preview(want))
    }

    @Test fun a_choice_said_that_matches_nothing_asks_with_the_labels() {
        val r = v("add a task stretch tomorrow at 9 am repeat fortnightly", "title" to "stretch", "repeat" to "fortnightly")
        assertTrue("$r", r is MapResult.Ask && r.missing == listOf("repeat") &&
            r.options["repeat"] == repeatLabels.values.toList() && "'fortnightly' is not one of them" in r.question)
        assertEquals(call("title" to "stretch", "due" to "2026-12-08T09:00", "repeat" to "daily"), answer(r, "Every day"))
        // a value the model put in a time span ("9 am") or made up is ignored: the default stays
        assertEquals(call("title" to "stretch", "due" to "2026-12-08T09:00", "repeat" to "never"),
            v("add a task stretch tomorrow at 9 am", "title" to "stretch", "repeat" to "9 am"))
        assertEquals(call("title" to "stretch", "due" to "2026-12-08T09:00", "repeat" to "never"),
            v("add a task stretch tomorrow at 9 am", "title" to "stretch", "repeat" to "biweekly"))
    }

    // ---- text without the words of other values ----

    @Test fun title_loses_words_used_by_a_date_an_item_or_a_choice() {
        val r = v("add a task stretch today at 1 pm", "title" to "stretch today") // 13:00 passed at 14:00: asked
        assertTrue("$r", r is MapResult.Ask && r.values["title"] == "stretch")
        assertEquals(call("title" to "send the report", "due" to "2026-12-08T09:00", "category" to "Work", "repeat" to "weekly"),
            v("add a task send the report every week from tomorrow at 9 am in the work category", "title" to "send the report every week", "category" to "work"))
        // a title that was only the item: the title is asked, the category kept
        val t = v("add a task in the shopping category", "title" to "shopping category")
        assertEquals(MapResult.Ask("Missing: task title. Try: <task title>", "add_task", mapOf("category" to "Shopping List", "repeat" to "never"),
            listOf("title")), t)
        assertEquals(call("title" to "buy bread", "category" to "Shopping List", "repeat" to "never"), answer(t, "buy bread"))
        // nothing used: unchanged, even with connectors
        assertEquals(call("title" to "talk to the team", "repeat" to "never"), v("add a task talk to the team", "title" to "talk to the team"))
    }

    // 0.7.1: a title word that is also an item or an option stays in the title unless the user marked it
    @Test fun title_words_that_name_an_item_stay_in_the_title() {
        categories += listOf("Travel", "Plants")
        for ((s, title) in listOf("add a task buy work shoes" to "buy work shoes", "add a task book travel insurance" to "book travel insurance",
                "add a task water the plants" to "water the plants")) {
            val cat = title.split(" ").first { w -> categories.any { it.equals(w, ignoreCase = true) } }
            assertEquals(s, call("title" to title, "repeat" to "never"), v(s, "title" to title))
            assertEquals(s, call("title" to title, "repeat" to "never"), v(s, "title" to title, "category" to cat))
        }
        // the model shortened the title around the item word: the word is still the title's, not a category
        val r = v("add a task buy work shoes", "title" to "buy shoes", "category" to "work")
        assertTrue("$r", r is MapResult.Ask && "category" !in r.values)
        // marked by the user: the category is taken, the title keeps its own words
        assertEquals(call("title" to "water the plants", "category" to "Plants", "repeat" to "never"),
            v("add a task water the plants in the plants category", "title" to "water the plants", "category" to "plants"))
        assertEquals(call("title" to "buy work shoes", "category" to "Shopping List", "repeat" to "never"),
            v("add a task buy work shoes in the shopping category", "title" to "buy work shoes", "category" to "shopping"))
    }

    @Test fun title_words_that_name_an_option_stay_in_the_title() {
        for (model in listOf<String?>(null, "daily"))
            assertEquals(call("title" to "read the daily news", "repeat" to "never"),
                v("add a task read the daily news", *listOfNotNull("title" to "read the daily news", model?.let { "repeat" to it }).toTypedArray()))
        for (model in listOf<String?>(null, "weekly"))
            assertEquals(call("title" to "plan the weekly review", "due" to "2026-12-08T09:00", "repeat" to "never"),
                v("add a task plan the weekly review tomorrow at 9 am", *listOfNotNull("title" to "plan the weekly review", model?.let { "repeat" to it }).toTypedArray()))
        // marked: the param's word before it, or a label of two words, even inside the model's title
        assertEquals(call("title" to "read the news", "due" to "2026-12-08T09:00", "repeat" to "daily"),
            v("add a task read the news repeat daily from tomorrow at 9 am","title" to "read the news repeat daily"))
        assertEquals(call("title" to "read the daily news", "due" to "2026-12-08T09:00", "repeat" to "weekly"),
            v("add a task read the daily news every week from tomorrow at 9 am", "title" to "read the daily news every week", "repeat" to "weekly"))
    }

    // 0.7.2: a repeat-style phrase that names no option exactly is asked, never matched loosely
    private fun askedRepeat(r: MapResult, phrase: String) = assertTrue("$r", r is MapResult.Ask && r.missing == listOf("repeat") &&
        r.options["repeat"] == repeatLabels.values.toList() && "'$phrase' is not one of them" in r.question && "category" !in r.values &&
        r.values["title"] == "stretch the legs" && r.values["due"] == "2026-12-08T09:00")

    @Test fun repeat_phrases_that_name_no_option_ask_whatever_the_model_gave() {
        val legs = "add a task stretch the legs tomorrow at 9 am repeat "
        // the values the model gave in the 0.7.1 Alkaa run, and others it might give
        for (m in listOf("every other week", "weekly", "Every week", "", "never"))
            askedRepeat(v(legs + "every other week", "title" to "stretch the legs", "category" to "week", "repeat" to m), "every other week")
        for (m in listOf("twice", "every two weeks", "weekly", ""))
            askedRepeat(v(legs + "every two weeks", "title" to "stretch the legs", "category" to "sport", "repeat" to m), "every two weeks")
        for (m in listOf("fortune", "fortnightly", "weekly", ""))
            askedRepeat(v(legs + "fortnightly", "title" to "stretch the legs", "category" to "fortune", "repeat" to m), "fortnightly")
        // without "repeat", and with a comma after it
        askedRepeat(v("add a task stretch the legs tomorrow at 9 am, every other week", "title" to "stretch the legs", "repeat" to "weekly"), "every other week")
        // answers: an exact option or label, never a loose one
        val r = v(legs + "every other week", "title" to "stretch the legs", "repeat" to "weekly")
        assertNull(answer(r, "every other week"))
        assertNull(answer(r, "every two weeks"))
        assertEquals(call("title" to "stretch the legs", "due" to "2026-12-08T09:00", "repeat" to "weekly"), answer(r, "Every week"))
        assertEquals(call("title" to "stretch the legs", "due" to "2026-12-08T09:00", "repeat" to "never"), answer(r, "never"))
        assertEquals(call("title" to "stretch the legs", "due" to "2026-12-08T09:00", "repeat" to "monthly"), answer(r, "repeat monthly"))
    }

    @Test fun exact_repeat_phrases_still_work() {
        val want = call("title" to "stretch the legs", "due" to "2026-12-08T09:00", "repeat" to "weekly")
        for (m in listOf("weekly", "week", "", "every other week"))
            assertEquals(m, want, v("add a task stretch the legs tomorrow at 9 am repeat every week", "title" to "stretch the legs", "repeat" to m))
        assertEquals(call("title" to "stretch the legs", "due" to "2026-12-08T09:00", "repeat" to "daily"),
            v("add a task stretch the legs tomorrow at 9 am repeat daily", "title" to "stretch the legs", "category" to "daily"))
        assertEquals(call("title" to "stretch the legs", "due" to "2026-12-08T09:00", "repeat" to "daily"),
            v("add a task stretch the legs every day at 9 am from tomorrow", "title" to "stretch the legs"))
        assertEquals(call("title" to "stretch the legs", "due" to "2026-12-08T09:00", "repeat" to "monthly"),
            v("add a task stretch the legs tomorrow at 9 am, every month", "title" to "stretch the legs", "repeat" to "monthly"))
        // the model's loose value with extra words names nothing; the sentence has no repeat phrase: the default
        assertEquals(call("title" to "stretch the legs", "due" to "2026-12-08T09:00", "repeat" to "never"),
            v("add a task stretch the legs tomorrow at 9 am", "title" to "stretch the legs", "repeat" to "every other week"))
        // "every" in the title without a unit word is the title's
        assertEquals(call("title" to "buy every flavour", "repeat" to "never"), v("add a task buy every flavour", "title" to "buy every flavour"))
    }

    @Test fun an_item_value_with_a_word_the_item_lacks_asks() {
        val r = v("add a task pay the bill in the old work category", "title" to "pay the bill", "category" to "old work")
        assertEquals(MapResult.Ask("Missing: category (no exact match for 'old work'; options: Work, Personal, Shopping List). Try: Work",
            "add_task", mapOf("title" to "pay the bill", "repeat" to "never"), listOf("category"),
            mapOf("category" to listOf("Work", "Personal", "Shopping List"))), r)
        // the kind word, filler and a plural are not extra words
        for (m in listOf("work category", "the work", "works"))
            assertEquals(m, call("title" to "pay the bill", "category" to "Work", "repeat" to "never"),
                v("add a task pay the bill in the $m category".replace("the the", "the"), "title" to "pay the bill", "category" to m))
        // one word of a longer name is still enough
        assertEquals(call("title" to "buy bread", "category" to "Shopping List", "repeat" to "never"),
            v("add a task buy bread in the shopping category", "title" to "buy bread", "category" to "shopping"))
    }

    @Test fun other_choices_and_items_a_modifier_or_an_extra_word_asks() {
        val r2 = galvanizer {
            screens("main"); items("plant") { listOf("Fen", "Basil", "Snake Plant") }
            action("set_units", "Set units") { choice("u", "metric", "imperial", label = "units"); examples("x"); handler {} }
            action("set_font", "Set the font") { number("size"); choice("style", "serif", "sans serif", required = false); examples("x"); handler {} }
            action("water", "Water a plant") { item("plant", "plant"); examples("x"); handler {} }
        }
        fun w(s: String, a: String, vararg kv: Pair<String, String>) = Validator.validate(MapResult.Call(a, mapOf(*kv)), s, r2.actions, today)
        for (m in listOf("metric", "non metric", ""))
            assertTrue(m, w("use non metric units", "set_units", "u" to m).let { it is MapResult.Ask && "'non metric' is not one of them" in it.question })
        // unchanged: a noun after the option, or the option alone
        assertEquals(MapResult.Call("set_units", mapOf("u" to "imperial")), w("use imperial units", "set_units", "u" to "imperial units"))
        assertEquals(MapResult.Call("set_font", mapOf("size" to "12", "style" to "sans serif")),
            w("font 12 sans serif font", "set_font", "size" to "12", "style" to "sans serif font"))
        // an item answer with a word the item does not have is no answer; the item's own words are
        val ask = w("water the big basil", "water", "plant" to "big basil") as MapResult.Ask
        assertNull(Validator.answer(ask, "big basil", r2.actions, today))
        assertEquals(MapResult.Call("water", mapOf("plant" to "Basil")), Validator.answer(ask, "the basil one", r2.actions, today))
        assertEquals(MapResult.Call("water", mapOf("plant" to "Snake Plant")), Validator.answer(ask, "snake plant", r2.actions, today))
    }

    // ---- requires ----

    @Test fun a_repeat_without_a_due_asks_for_the_due() {
        val r = v("add a task water the plants every week", "title" to "water the plants", "category" to "week")
        assertEquals(MapResult.Ask("Missing: due date and time (needed for the repeat). Try: friday 9 am", "add_task",
            mapOf("title" to "water the plants", "repeat" to "weekly"), listOf("due")), r)
        assertEquals(call("title" to "water the plants", "due" to "2026-12-12T08:00", "repeat" to "weekly"), answer(r, "saturday at 8 am"))
        assertEquals(call("title" to "water the plants", "due" to "2026-12-12T08:00", "repeat" to "weekly"),
            v("add a task water the plants every week from saturday at 8 am", "title" to "water the plants"))
        // the default (never) needs no due, nor does never said
        assertEquals(call("title" to "water the plants", "repeat" to "never"), v("add a task water the plants", "title" to "water the plants"))
    }

    @Test fun check_and_build_validate_requires_and_choice_phrases() {
        assertEquals(emptyList<String>(), Galvanizer.check(reg))
        fun warnings(block: ActionBuilder.() -> Unit) = Galvanizer.check(galvanizer { screens("a"); action("x", "X") { examples("x"); block(); handler {} } })
        assertTrue(warnings { text("a"); text("b", required = false); requires("a", "b") }.single().contains("'a' is required"))
        assertTrue(warnings { text("a", required = false); text("b"); requires("a", "b") }.single().contains("already required"))
        assertEquals(2, warnings { text("a", required = false); text("b", required = false); requires("a", "b"); requires("b", "a") }.size)
        assertTrue(warnings { choice("c", "daily", "weekly", aliases = mapOf("daily" to listOf("often"), "weekly" to listOf("often"))) }
            .single().contains("'often' names daily and weekly"))
        assertTrue(runCatching { galvanizer { screens("a"); action("x", "X") { text("a"); requires("a", "zzz"); handler {} } } }.isFailure)
        assertTrue(runCatching { galvanizer { screens("a"); action("x", "X") { choice("c", "a", "b", labels = mapOf("z" to "Z")); handler {} } } }.isFailure)
    }
}
