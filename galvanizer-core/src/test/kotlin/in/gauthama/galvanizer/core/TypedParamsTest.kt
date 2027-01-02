package `in`.gauthama.galvanizer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/** 0.9.0: typed handles (v[p]), .optional() / .default(), and the handler's result passed to the inverse. */
class TypedParamsTest {
    private val today = LocalDate.parse("2026-12-07")
    private val now = LocalTime.of(14, 0)
    private val tables = listOf("Window", "Garden", "Bar")
    private val careTasks = arrayOf("water", "feed", "repot", "prune", "mist", "rotate", "clean", "pests", "propagate", "sun")
    private val got = ArrayList<String>()

    /** The guided booking of GuidedSessionTest, declared with the older forms. */
    private val legacy = galvanizer {
        items("table") { tables }
        action("book_table", "Book a table") {
            guided()
            text("name", label = "name for the booking", example = "Rao")
            date("day")
            time("at", label = "time")
            number("people", label = "number of people")
            choice("area", "inside", "terrace", required = false, default = "inside", labels = mapOf("inside" to "Inside", "terrace" to "Terrace"))
            item("table", "table", required = false, none = "Any table")
            duration("stay", required = false, none = "No limit")
            text("note", required = false, none = "No note")
            choice("task", *careTasks, required = true)
            examples("book a table for 4 tomorrow at 8 pm")
            handler {}
        }
    }

    /** The same action with typed handles; the handler reads every value with its type. */
    private val typed = galvanizer {
        items("table") { tables }
        action("book_table", "Book a table") {
            guided()
            val name = text("name", label = "name for the booking", example = "Rao")
            val day = date("day")
            val at = time("at", label = "time")
            val people = number("people", label = "number of people")
            val area = choice("area", "inside", "terrace", labels = mapOf("inside" to "Inside", "terrace" to "Terrace")).default("inside")
            val table = item("table").optional(none = "Any table")
            val stay = duration("stay").optional(none = "No limit")
            val note = text("note").optional(none = "No note")
            val task = choice("task", *careTasks)
            examples("book a table for 4 tomorrow at 8 pm")
            handler { v ->
                val d: LocalDate = v[day]; val t: LocalTime = v[at]; val n: Double = v[people]; val a: String = v[area]
                val tb: String? = v[table]; val s: Duration? = v[stay]; val no: String? = v[note]; val k: String = v[task]
                got += listOf(v[name], "$d", "$t", "$n", a, "$tb", "$s", "$no", k).joinToString("|")
            }
        }
    }

    @Test fun typed_declarations_give_the_same_params_as_the_older_forms() {
        assertEquals(legacy.action("book_table")!!.params, typed.action("book_table")!!.params)
        assertEquals(emptyList<String>(), Galvanizer.check(typed))
    }

    @Test fun a_guided_session_with_optional_values_defaults_and_ten_options_gives_typed_values() {
        val a = typed.action("book_table")!!
        val first = MapResult.Call("book_table", mapOf("name" to "Rao", "day" to "tomorrow", "at" to "8 pm", "people" to "4"))
        val validated = Galvanizer(typed, object : Mapper { override fun map(sentence: String, actions: List<ActionSpec>, today: LocalDate) = first },
            now = { now }, today = { today }).propose("book a table for 4 tomorrow at 8 pm under the name Rao", DEFAULT_SCREEN)
        val s = GuidedSession.start(a, validated, { today }, { now }, Locale.UK)
        s.answer("propagate") // the 10-option choice is the one value still missing
        val sum = s.step as GuidedStep.Summary
        assertEquals(listOf("Area: Inside", "Table: Any table", "Stay: No limit", "Note: No note", "Task: propagate"),
            sum.lines.drop(4).map { "${it.label}: ${it.value}" })
        val call = (s.confirm() as GuidedStep.Finished).call
        assertTrue(Executor(typed).execute(call, DEFAULT_SCREEN, confirmed = true) is ExecResult.Done)
        assertEquals(listOf("Rao|2026-12-08|20:00|4.0|inside|null|null|null|propagate"), got)
    }

    @Test fun a_default_fills_in_when_the_value_is_missing_and_options_are_set_values() {
        Executor(typed).execute(MapResult.Call("book_table", mapOf("name" to "Rao", "day" to "2026-12-08", "at" to "20:00", "people" to "2",
            "table" to "Garden", "stay" to "5400", "note" to "window seat", "task" to "sun")), DEFAULT_SCREEN, confirmed = true)
        assertEquals(listOf("Rao|2026-12-08|20:00|2.0|inside|Garden|PT1H30M|window seat|sun"), got)
    }

    @Test fun a_live_none_label_shows_what_the_app_holds_each_time_the_summary_is_shown() {
        var onForm = "Food"
        val reg = galvanizer {
            items("category") { listOf("Food", "Travel") }
            action("fill", "Fill the form") {
                guided()
                val amount = number("amount")
                val category = item("category").optional { onForm }
                val blank = text("note").optional { " " } // blank: falls back to "Not set"
                examples("250 for food")
                handler { v -> got += "${v[amount]}|${v[category]}|${v[blank]}" }
            }
        }
        // one required value: only the advice note (here the summary is the point)
        assertEquals(listOf("action 'fill': guided with one required value adds nothing; a single sentence does the same"), Galvanizer.check(reg))
        val a = reg.action("fill")!!
        val s = GuidedSession.start(a, MapResult.Call("fill", mapOf("amount" to "250")), { today }, { now }, Locale.UK)
        fun lines() = (s.step as GuidedStep.Summary).lines.map { "${it.label}: ${it.value} ${it.set}" }
        assertEquals(listOf("Amount: 250 true", "Category: Food false", "Note: Not set false"), lines())
        onForm = "Travel"
        assertEquals("Travel", s.display(a.param("category")!!))
        // the handler still gets no value: the app keeps what it holds
        assertTrue(Executor(reg).execute((s.confirm() as GuidedStep.Finished).call, DEFAULT_SCREEN, confirmed = true) is ExecResult.Done)
        assertEquals(listOf("250.0|null|null"), got)
    }

    @Test fun a_none_label_can_name_a_default_that_depends_on_a_said_value() {
        val accounts = listOf("Bank", "Cash", "Card")
        val reg = galvanizer {
            items("account") { accounts }
            action("move", "Move money") {
                guided()
                val amount = number("amount")
                val from = item("from", "account").optional { "Bank" }
                val to = item("to", "account").optionalShowing { said -> accounts.firstOrNull { it != (said["from"] ?: "Bank") } }
                examples("move 100 from cash")
                handler { v -> got += "${v[amount]}|${v[from]}|${v[to]}" }
            }
        }
        val a = reg.action("move")!!
        fun toShown(s: GuidedSession) = (s.step as GuidedStep.Summary).lines.single { it.field == "to" }.value
        // nothing said: counted from the default
        assertEquals("Cash", toShown(GuidedSession.start(a, MapResult.Call("move", mapOf("amount" to "100")), { today }, { now }, Locale.UK)))
        // from said: counted from it
        val s = GuidedSession.start(a, MapResult.Call("move", mapOf("amount" to "100", "from" to "Cash")), { today }, { now }, Locale.UK)
        assertEquals("Bank", toShown(s))
        // from changed in the summary: the label follows
        s.change("from")
        s.answer("Bank")
        assertEquals("Cash", toShown(s))
        // the handler still gets no value for the one not said
        assertTrue(Executor(reg).execute((s.confirm() as GuidedStep.Finished).call, DEFAULT_SCREEN, confirmed = true) is ExecResult.Done)
        assertEquals(listOf("100.0|Bank|null"), got)
    }

    @Test fun mistakes_are_rejected_when_the_registry_is_built() {
        fun fails(block: ActionBuilder.() -> Unit) = assertTrue(runCatching { galvanizer { items("t") { emptyList() }; action("x", "X") { block(); handler {} } } }.isFailure)
        fails { choice("repeat", "never", "daily").default("weekly") }   // not an option
        fails { dateTime("due").default("tomorrow") }                    // no default for a date-time
        fails { item("t").default("a") }                                 // nor for an item
        fails { date("day").default("someday") }                         // not a date
        fails { text("note").optional(none = " ") }                      // none needs a label
        fails { text("note").default("x").optional() }                   // already optional
    }

    @Test fun guided_check_still_needs_none_or_a_default_for_an_optional_value() {
        val reg = galvanizer { action("x", "X") { guided(); text("a"); text("b").optional(); examples("x"); handler {} } }
        assertTrue(Galvanizer.checkAll(reg).any { it.severity == Severity.ERROR && "optional param 'b' needs a default" in it.message })
    }

    @Test fun a_replaced_or_foreign_handle_fails_with_a_clear_message() {
        lateinit var old: Req<String>
        lateinit var other: Req<String>
        val reg = galvanizer {
            action("a", "A") { old = text("note"); old.optional(); handler { v -> got += v[old] } }
            action("b", "B") { other = text("title"); handler { v -> got += "${v[other]}" } }
            action("c", "C") { text("title"); handler { v -> got += v[other] } }
        }
        val e1 = (Executor(reg).execute(MapResult.Call("a", mapOf("note" to "x")), DEFAULT_SCREEN) as ExecResult.Failed).error
        assertTrue(e1.message!!, "use the handle optional() returned" in e1.message!!)
        val e2 = (Executor(reg).execute(MapResult.Call("c", mapOf("title" to "x")), DEFAULT_SCREEN) as ExecResult.Failed).error
        assertTrue(e2.message!!, "belongs to action 'b'" in e2.message!!)
    }

    @Test fun older_forms_return_handles_with_a_nullable_value_and_requires_takes_handles() {
        lateinit var note: Param<String>
        val reg = galvanizer {
            action("a", "A") {
                val title = text("title")
                note = text("note", required = false)
                val due = date("due").optional(); val repeat = choice("repeat", "never", "daily").default("never")
                requires(repeat, due)
                handler { v -> got += "${v[title]} ${v[note]}" }
            }
        }
        assertEquals(listOf("repeat" to "due"), reg.action("a")!!.requires)
        Executor(reg).execute(MapResult.Call("a", mapOf("title" to "x")), DEFAULT_SCREEN)
        assertEquals(listOf("x null"), got)
    }

    @Test fun the_inverse_receives_the_handlers_result() {
        var nextId = 41L
        val reg = galvanizer {
            action("add", "Add") {
                val title = text("title")
                handler { v -> got += v[title]; ++nextId }.inverse { v, id -> got += "remove $id ${v[title]}" }
            }
        }
        val done = Executor(reg).execute(MapResult.Call("add", mapOf("title" to "milk")), DEFAULT_SCREEN) as ExecResult.Done
        done.undo!!()
        assertEquals(listOf("milk", "remove 42 milk"), got)
        // an async handler reports its result with ok(result)
        val async = galvanizer { action("add", "Add") { handlerAsync { _, c -> c.ok("id-7") }.inverse { _, r -> got += "undo $r" } } }
        var r: ExecResult? = null
        Executor(async).execute(MapResult.Call("add", emptyMap()), DEFAULT_SCREEN, false) { r = it }
        (r as ExecResult.Done).undo!!()
        assertEquals("undo id-7", got.last())
    }
}
