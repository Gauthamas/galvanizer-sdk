package `in`.gauthama.galvanizer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Scripted fake mapper: returns the result given for a sentence and records what it was offered. */
class FakeMapper(private val script: Map<String, MapResult>) : Mapper {
    var offered: List<String> = emptyList()
    override fun map(sentence: String, actions: List<ActionSpec>, today: LocalDate): MapResult {
        offered = actions.map { it.name }
        return script[sentence] ?: MapResult.None
    }
}

class CoreTest {
    private val today = LocalDate.parse("2026-12-01") // a Tuesday
    private val log = ArrayList<String>()

    private val reg = galvanizer {
        screens("inbox", "compose")
        action("archive_email", "Archive an email") {
            text("email"); availableOn("inbox")
            handler { log += "archive ${it.text("email")}" }
            inverse { log += "unarchive ${it.text("email")}" }
        }
        action("snooze_email", "Snooze an email until a date") {
            text("email"); date("until"); availableOn("inbox")
            handler { log += "snooze ${it.text("email")} ${it.date("until")}" }
        }
        action("delete_email", "Delete an email") {
            text("email"); availableOn("inbox"); destructive()
            handler { log += "delete ${it.text("email")}" }
        }
        action("set_font", "Set the font size") {
            number("size"); choice("style", "serif", "sans serif", required = false)
            handler { log += "font ${it.number("size")} ${if (it.has("style")) it.choice("style") else "-"}" }
        }
        action("send_email", "Send the draft") {
            availableOn("compose")
            handler { error("smtp down") }
        }
        action("buy", "Buy something on a date") {
            text("item", label = "what to buy", example = "soap"); date("when"); availableOn("inbox")
            handler { log += "buy ${it.text("item")} ${it.date("when")}" }
        }
        action("water_plant", "Water a plant") {
            text("plant"); date("on", required = false, default = "today"); number("litres", required = false)
            handler { log += "water ${it.text("plant")} ${it.date("on")}" }
        }
        action("book_trip", "Book a trip between two dates") {
            date("from"); date("to")
            handler { log += "trip ${it.date("from")} ${it.date("to")}" }
        }
    }

    private fun v(r: MapResult, sentence: String, screen: String = "inbox") = Validator.validate(r, sentence, reg.available(screen), today)
    private fun call(a: String, vararg kv: Pair<String, String>) = MapResult.Call(a, mapOf(*kv))

    // ---- Registry ----
    @Test fun availability_by_screen() {
        assertEquals(listOf("archive_email", "snooze_email", "delete_email", "set_font", "buy", "water_plant", "book_trip"), reg.available("inbox").map { it.name })
        assertEquals(listOf("set_font", "send_email", "water_plant", "book_trip"), reg.available("compose").map { it.name })
    }

    @Test fun registry_rejects_mistakes() {
        fun fails(block: RegistryBuilder.() -> Unit) = assertTrue(runCatching { galvanizer(block) }.isFailure)
        fails { screens("a"); action("x", "X") { availableOn("b"); handler {} } }      // unknown screen
        fails { screens("a"); action("x", "X") { handler {} }; action("x", "Y") { handler {} } } // duplicate action
        fails { screens("a"); action("x", "X") { text("p"); text("p"); handler {} } }  // duplicate param
        fails { screens("a"); action("x", "X") { } }                                    // no handler
        assertEquals(setOf(DEFAULT_SCREEN), galvanizer { action("x", "X") { handler {} } }.screens) // 0.9.0: no screens = one default screen
        assertTrue(runCatching { reg.available("settings") }.isFailure)
    }

    // ---- Validator ----
    @Test fun text_must_appear_in_sentence() {
        assertEquals(call("archive_email", "email" to "Receipt from Uber"), v(call("archive_email", "email" to "Receipt from Uber."), "archive the receipt from uber"))
        assertEquals(MapResult.Ask("Missing: email. Try: <email>", "archive_email", mapOf(), listOf("email")), v(call("archive_email", "email" to "usber receipt"), "archive the receipt from uber"))
        assertEquals(MapResult.Ask("Missing: email. Try: <email>", "archive_email", mapOf(), listOf("email")), v(call("archive_email", "email" to "ub"), "archive the receipt from uber")) // part of a word
    }

    @Test fun missing_required_becomes_ask_and_optional_stays_out() {
        assertEquals(MapResult.Ask("Missing: email. Try: <email>", "archive_email", mapOf(), listOf("email")), v(call("archive_email"), "archive it"))
        assertEquals(call("set_font", "size" to "14"), v(call("set_font", "size" to "14"), "font size 14"))
    }

    // ---- A mapper's Ask that names an action (format-2 models: "name|key=v|other=?") is checked like a call ----
    private fun ask(a: String, values: Map<String, String>, missing: List<String>) = MapResult.Ask("model question", a, values, missing)
    @Test fun mapper_ask_with_action_keeps_only_checked_values() {
        // a kept value that is in the sentence stays; the missing one is asked with the core's question
        assertEquals(MapResult.Ask("Missing: until. Try: today", "snooze_email", mapOf("email" to "newsletter"), listOf("until")),
            v(ask("snooze_email", mapOf("email" to "newsletter"), listOf("until")), "snooze the newsletter"))
        // a kept value that is not in the sentence is dropped and asked for too, in declared order
        assertEquals(MapResult.Ask("Missing: what to buy, when. Try: soap today", "buy", mapOf(), listOf("item", "when")),
            v(ask("buy", mapOf("item" to "milk"), listOf("when")), "buy something"))
        // a date the model kept is read from the sentence like a call's
        assertEquals(MapResult.Ask("Missing: what to buy. Try: soap", "buy", mapOf("when" to "2026-12-02"), listOf("item")),
            v(ask("buy", mapOf("when" to "tomorrow"), listOf("item")), "buy it tomorrow"))
    }
    @Test fun mapper_ask_with_action_unavailable_is_none_and_bare_ask_unchanged() {
        assertEquals(MapResult.None, v(ask("send_email", mapOf(), listOf()), "send it", "inbox"))
        assertEquals(MapResult.None, v(ask("fly_to_moon", mapOf(), listOf("x")), "fly"))
        assertEquals(MapResult.Ask("Please say the whole command"), v(MapResult.Ask("Please say the whole command"), "do the thing"))
    }
    @Test fun mapper_ask_that_marks_only_an_optional_param_is_a_call() {
        // nothing required is missing after the check: the optional param is left out, as for a call
        assertEquals(call("water_plant", "plant" to "fern", "on" to "2026-12-01"), v(ask("water_plant", mapOf("plant" to "fern"), listOf("litres")), "water the fern"))
    }

    @Test fun unknown_or_unavailable_action_is_none_and_unknown_keys_dropped() {
        assertEquals(MapResult.None, v(call("fly_to_moon"), "fly me to the moon"))
        assertEquals(MapResult.None, v(call("send_email"), "send it", "inbox"))
        assertEquals(call("archive_email", "email" to "newsletter"), v(call("archive_email", "email" to "newsletter", "folder" to "x"), "archive the newsletter"))
    }

    @Test fun numbers_and_choices_are_parsed_not_span_checked() {
        assertEquals(call("set_font", "size" to "21", "style" to "serif"), v(call("set_font", "size" to "twenty one", "style" to "Serif"), "make the font twenty one serif"))
        assertEquals(call("set_font", "size" to "12.5", "style" to "sans serif"), v(call("set_font", "size" to "12.5", "style" to "sans serf"), "font 12.5 sans serif"))
        assertEquals(MapResult.Ask("Missing: size. Try: 2", "set_font", mapOf(), listOf("size")), v(call("set_font", "size" to "big"), "big font"))
        // 0.7.0 (changed): an optional choice value the user said that matches no option is asked, with the options
        // (before: dropped). A value the model made up (not in the sentence) is still dropped.
        assertEquals(MapResult.Ask("Missing: style ('mono' is not one of them; options: serif, sans serif). Try: serif", "set_font",
            mapOf("size" to "12"), listOf("style"), mapOf("style" to listOf("serif", "sans serif"))),
            v(call("set_font", "size" to "12", "style" to "mono"), "font 12 mono"))
        assertEquals(call("set_font", "size" to "12"), v(call("set_font", "size" to "12", "style" to "mono"), "font 12"))
    }

    @Test fun date_from_sentence_fixes_partial_model_value() {
        // the model copied only part of the date; the sentence wins
        assertEquals(call("snooze_email", "email" to "message from sam", "until" to "2027-01-03"),
            v(call("snooze_email", "email" to "message from sam", "until" to "january"), "snooze the message from sam until 3 january"))
        assertEquals("2026-12-10", (v(call("snooze_email", "email" to "newsletter", "until" to "10"), "snooze the newsletter until 10 december") as MapResult.Call).values["until"])
        assertEquals("2026-12-02", (v(call("snooze_email", "email" to "newsletter", "until" to "today"), "snooze the newsletter till tomorrow") as MapResult.Call).values["until"])
        assertEquals("2027-01-03", Validator.date("snooze it until jan. 3", "", today))
        // required date left out by the model but said by the user
        assertEquals("2026-12-02", (v(call("snooze_email", "email" to "newsletter"), "snooze the newsletter till tomorrow") as MapResult.Call).values["until"])
    }

    @Test fun date_is_never_taken_from_the_model_when_the_sentence_has_none() {
        assertNull(Validator.date("snooze it", "2026-12-05", today)) // 0.6.1: was the model's value
        assertNull(Validator.date("snooze it", "january", today))      // partial and nothing in the sentence
        assertEquals(MapResult.Ask("Missing: until. Try: today", "snooze_email", mapOf("email" to "newsletter"), listOf("until")), v(call("snooze_email", "email" to "newsletter", "until" to "soon"), "snooze the newsletter"))
    }

    @Test fun several_dates_need_the_model_to_pick_one_of_them() {
        assertEquals(call("book_trip", "from" to "2026-12-05", "to" to "2026-12-09"),
            v(call("book_trip", "from" to "5 december", "to" to "9 december"), "book a trip from 5 december to 9 december"))
        assertEquals(MapResult.Ask("Missing: to. Try: today", "book_trip", mapOf("from" to "2026-12-05"), listOf("to")), v(call("book_trip", "from" to "5 december", "to" to "january"), "book a trip from 5 december to 9 december"))
        // two date params, one date in the sentence: no copying it into both
        assertEquals(MapResult.Ask("Missing: to. Try: today", "book_trip", mapOf("from" to "2026-12-05"), listOf("to")), v(call("book_trip", "from" to "5 december", "to" to "december"), "book a trip from 5 december"))
    }

    @Test fun month_words_inside_other_words_are_not_dates() {
        assertEquals(emptyList<LocalDate>(), Dates.findAll("marketing 5 people", today))
        assertEquals(listOf(LocalDate.parse("2027-03-05")), Dates.findAll("march 5", today))
    }

    @Test fun unsure_keeps_only_available_candidates() {
        assertEquals(MapResult.Unsure(listOf("archive_email")), v(MapResult.Unsure(listOf("archive_email", "send_email")), "do the email thing"))
        assertEquals(MapResult.None, v(MapResult.Unsure(listOf("send_email")), "send", "inbox"))
    }

    @Test fun unsure_with_reason_survives_without_candidates() {
        val r = MapResult.Unsure(emptyList(), "Took too long, try again")
        assertEquals(r, v(r, "archive the newsletter"))
        assertEquals(MapResult.Unsure(listOf("archive_email"), "why"), v(MapResult.Unsure(listOf("archive_email", "send_email"), "why"), "x"))
    }

    // ---- Ask: all missing params, placeholders, defaults, one answer ----
    private fun askOf(r: MapResult) = r as MapResult.Ask

    @Test fun buy_something_names_every_missing_param() {
        val r = askOf(v(call("buy", "item" to "something"), "buy something"))
        assertEquals("Missing: what to buy, when. Try: soap today", r.question)
        assertEquals("buy", r.action); assertEquals(listOf("item", "when"), r.missing); assertEquals(emptyMap<String, String>(), r.values)
    }

    @Test fun placeholders_are_never_a_value() {
        for (w in listOf("something", "it", "this", "that", "stuff", "the thing"))
            assertEquals(w, listOf("email"), askOf(v(call("archive_email", "email" to w), "archive $w")).missing)
        val a = askOf(v(call("buy", "item" to "something"), "buy something"))
        assertNull(Validator.fill(a, "it today", reg.available("inbox"), today))
    }

    @Test fun one_answer_fills_all_missing() {
        val a = askOf(v(call("buy", "item" to "something"), "buy something"))
        assertEquals(call("buy", "item" to "soap", "when" to "2026-12-01"), Validator.fill(a, "soap today", reg.available("inbox"), today))
        assertEquals(call("buy", "item" to "Dish Soap", "when" to "2026-12-02"), Validator.fill(a, "the Dish Soap tomorrow", reg.available("inbox"), today))
    }

    @Test fun an_answer_that_fills_only_one_is_null() {
        val a = askOf(v(call("buy", "item" to "something"), "buy something"))
        assertNull(Validator.fill(a, "soap", reg.available("inbox"), today))
        assertNull(Validator.fill(a, "today", reg.available("inbox"), today))
    }

    @Test fun a_new_command_as_the_answer_is_null() {
        val a = askOf(v(call("archive_email"), "archive it"))
        assertNull(Validator.fill(a, "delete the invoice", reg.available("inbox"), today))
        assertEquals(call("archive_email", "email" to "invoice"), Validator.fill(a, "the invoice", reg.available("inbox"), today))
    }

    @Test fun fill_numbers_and_choices_by_their_rules() {
        val a = askOf(v(call("set_font"), "set the font"))
        assertEquals(listOf("size"), a.missing) // style is optional: never asked
        assertEquals(call("set_font", "size" to "14"), Validator.fill(a, "fourteen", reg.available("inbox"), today))
        assertNull(Validator.fill(a, "big", reg.available("inbox"), today))
    }

    @Test fun optional_default_applies_and_is_never_asked() {
        assertEquals(call("water_plant", "plant" to "fern", "on" to "2026-12-01"), v(call("water_plant", "plant" to "fern"), "water the fern"))
        assertEquals(call("water_plant", "plant" to "fern", "on" to "2026-12-01"), v(call("water_plant", "plant" to "fern", "on" to "the fern"), "water the fern"))
        assertTrue(runCatching { galvanizer { screens("a"); action("x", "X") { text("p", required = true, default = "y"); handler {} } } }.isFailure) // required + default
    }

    // ---- item: one of the app's existing items ----
    private val plantList = mutableListOf("fen", "basil", "boston fern")
    private val ireg = galvanizer {
        screens("plants")
        items("plant") { plantList }
        action("water", "Water a plant") { item("plant", "plant", label = "which plant"); date("on", required = false, default = "today"); handler { log += "water ${it.item("plant")}" } }
        action("trim", "Trim a plant") { item("plant", "plant"); handler {} }
    }
    private fun iv(r: MapResult, sentence: String) = Validator.validate(r, sentence, ireg.available("plants"), today)

    @Test fun item_matches_one_existing_item_and_uses_its_canonical_name() {
        assertEquals(call("water", "plant" to "basil", "on" to "2026-12-01"), iv(call("water", "plant" to "Basil"), "water the Basil"))
        assertEquals(call("water", "plant" to "boston fern", "on" to "2026-12-01"), iv(call("water", "plant" to "fern"), "water the fern")) // part of the name
        assertEquals(call("water", "plant" to "basil", "on" to "2026-12-01"), iv(call("water", "plant" to "basill"), "water the basill")) // typo, 5+ letters
        // the preview shows the canonical name, not what was typed
        assertEquals("Water a plant: plant basil, on 01-12-2026", Executor(ireg).preview(iv(call("water", "plant" to "basill"), "water the basill") as MapResult.Call))
    }

    @Test fun fern_does_not_match_fen() {
        plantList.remove("boston fern") // only "fen" and "basil" left
        val r = iv(call("water", "plant" to "fern"), "water the fern")
        assertEquals(listOf("plant"), (r as MapResult.Ask).missing) // "fen" is 3 letters: no typo match
        // 0.7.0 (changed): the plant the user named matches none: the question lists the current plants (before:
        // "Missing: which plant. Try: fen")
        assertEquals("Missing: which plant (no match for 'fern'; options: fen, basil). Try: fen", r.question)
        assertEquals(listOf("fen", "basil"), r.options["plant"])
        assertEquals(listOf("fen"), Validator.matchItems(plantList, "fen"))
    }

    @Test fun two_close_matches_ask_with_both_as_options() {
        plantList += "basel"
        val r = iv(call("water", "plant" to "basol"), "water the basol") // one typo from basil and from basel
        // 0.7.0 (changed): an Ask with both as options, the other values kept (before: Unsure "Did you mean basil or
        // basel? Say the whole command again.")
        assertEquals(MapResult.Ask("Missing: which plant (which one: 'basol'; options: basil, basel). Try: basil", "water",
            mapOf("on" to "2026-12-01"), listOf("plant"), mapOf("plant" to listOf("basil", "basel"))), r)
        assertEquals(call("water", "plant" to "basel", "on" to "2026-12-01"), Validator.answer(r as MapResult.Ask, "basel", ireg.available("plants"), today))
        // an exact name still wins over close ones
        assertEquals(call("water", "plant" to "basel", "on" to "2026-12-01"), iv(call("water", "plant" to "basel"), "water the basel"))
    }

    @Test fun item_must_be_in_the_sentence_and_not_a_placeholder() {
        assertEquals(listOf("plant"), (iv(call("water", "plant" to "basil"), "water it") as MapResult.Ask).missing)
        assertEquals(listOf("plant"), (iv(call("water", "plant" to "it"), "water it") as MapResult.Ask).missing)
    }

    @Test fun item_list_is_read_live() {
        assertEquals(listOf("plant"), (iv(call("trim", "plant" to "rose"), "trim the rose") as MapResult.Ask).missing)
        plantList += "rose"
        assertEquals(call("trim", "plant" to "rose"), iv(call("trim", "plant" to "rose"), "trim the rose"))
    }

    @Test fun fill_matches_items_from_the_answer() {
        val a = iv(call("trim", "plant" to "something"), "trim something") as MapResult.Ask
        assertEquals(call("trim", "plant" to "basil"), Validator.fill(a, "the basil", ireg.available("plants"), today))
        assertNull(Validator.fill(a, "the rose", ireg.available("plants"), today))     // not an existing item
        plantList += "basel"
        assertNull(Validator.fill(a, "basol", ireg.available("plants"), today))        // two close matches
    }

    @Test fun items_must_be_declared() {
        assertTrue(runCatching { galvanizer { screens("a"); action("x", "X") { item("p", "plant"); handler {} } } }.isFailure)
    }

    // ---- Executor ----
    @Test fun executor_rechecks_availability() {
        val ex = Executor(reg)
        val r = ex.execute(call("archive_email", "email" to "newsletter"), "compose")
        assertTrue(r is ExecResult.Blocked); assertTrue(log.isEmpty())
    }

    @Test fun destructive_needs_confirm_and_no_inverse_means_no_undo() {
        val ex = Executor(reg); val c = call("delete_email", "email" to "invoice")
        assertEquals(ExecResult.NeedsConfirm, ex.execute(c, "inbox"))
        assertTrue(log.isEmpty())
        val done = ex.execute(c, "inbox", confirmed = true) as ExecResult.Done
        assertNull(done.undo); assertEquals(listOf("delete invoice"), log)
    }

    @Test fun no_inverse_does_not_force_confirm() {
        val done = Executor(reg).execute(call("set_font", "size" to "14"), "inbox") as ExecResult.Done
        assertNull(done.undo); assertEquals(listOf("font 14.0 -"), log)
    }

    @Test fun inverse_gives_undo() {
        val done = Executor(reg).execute(call("archive_email", "email" to "newsletter"), "inbox") as ExecResult.Done
        assertNotNull(done.undo); done.undo!!.invoke()
        assertEquals(listOf("archive newsletter", "unarchive newsletter"), log)
    }

    // ---- async handlers (Completion) ----
    private var pendingDone: Completion? = null
    private val asyncReg = galvanizer {
        screens("inbox")
        action("archive_email", "Archive an email") {
            text("email"); timeoutMs(500)
            handlerAsync { v, done -> log += "start ${v.text("email")}"; pendingDone = done }
            inverseAsync { v, done -> log += "undo start ${v.text("email")}"; pendingDone = done }
        }
        action("send_email", "Send") { handlerAsync { _, _ -> error("offline") } }
    }

    @Test fun async_done_only_after_ok() {
        val results = ArrayList<ExecResult>()
        val c = call("archive_email", "email" to "newsletter")
        Executor(asyncReg).execute(c, "inbox", false) { results += it }
        assertEquals(listOf("start newsletter"), log); assertTrue(results.isEmpty())
        val t = Thread { pendingDone!!.ok() }; t.start(); t.join() // ok from another thread
        assertEquals(1, results.size); assertTrue(results[0] is ExecResult.Done)
        assertEquals(500L, asyncReg.action("archive_email")!!.timeoutMs)
        assertEquals(DEFAULT_TIMEOUT_MS, reg.action("archive_email")!!.timeoutMs)
    }

    @Test fun async_second_report_is_ignored() {
        val results = ArrayList<ExecResult>()
        Executor(asyncReg).execute(call("archive_email", "email" to "x"), "inbox", false) { results += it }
        pendingDone!!.fail(IllegalStateException("disk full")); pendingDone!!.ok(); pendingDone!!.fail(RuntimeException())
        assertEquals(1, results.size); assertEquals("disk full", (results[0] as ExecResult.Failed).error.message)
    }

    @Test fun async_throw_before_ok_is_failed() {
        val results = ArrayList<ExecResult>()
        Executor(asyncReg).execute(call("send_email"), "inbox", false) { results += it }
        assertEquals("offline", (results.single() as ExecResult.Failed).error.message)
    }

    @Test fun async_handler_is_blocked_in_the_sync_form_and_nothing_runs() {
        assertTrue(Executor(asyncReg).execute(call("archive_email", "email" to "x"), "inbox") is ExecResult.Blocked)
        assertTrue(log.isEmpty())
    }

    @Test fun async_undo_ends_when_the_inverse_reports() {
        var done: ExecResult.Done? = null
        Executor(asyncReg).execute(call("archive_email", "email" to "x"), "inbox", false) { done = it as ExecResult.Done }
        pendingDone!!.ok()
        val u = done!!.undo!!; assertTrue(u.isAsync); assertEquals(500L, u.timeoutMs)
        assertTrue(runCatching { u() }.isFailure) // the sync form refuses an async inverse, nothing starts
        val results = ArrayList<ExecResult>()
        u.start { results += it }
        assertEquals(listOf("start x", "undo start x"), log); assertTrue(results.isEmpty())
        pendingDone!!.ok()
        assertTrue(results.single() is ExecResult.Done)
    }

    @Test fun two_handlers_are_refused() {
        assertTrue(runCatching { galvanizer { screens("a"); action("x", "X") { handler {}; handlerAsync { _, d -> d.ok() } } } }.isFailure)
    }

    @Test fun handler_failure_is_reported() {
        val r = Executor(reg).execute(call("send_email"), "compose")
        assertTrue(r is ExecResult.Failed && r.error.message == "smtp down")
    }

    @Test fun preview_text() {
        assertEquals("Snooze an email until a date: email newsletter, until 10-12-2026",
            Executor(reg).preview(call("snooze_email", "email" to "newsletter", "until" to "2026-12-10")))
    }

    // ---- Five flows end to end with the fake mapper ----
    @Test fun five_flows() {
        val fake = FakeMapper(mapOf(
            "archive the newsletter" to call("archive_email", "email" to "newsletter"),
            "deal with that email" to MapResult.Unsure(listOf("archive_email", "delete_email")),
            "order a pizza" to MapResult.None,
            "snooze the newsletter" to call("snooze_email", "email" to "newsletter"),
            "delete the invoice" to call("delete_email", "email" to "invoice"),
        ))
        val g = Galvanizer(reg, fake) { today }

        // 1. call
        val c = g.propose("archive the newsletter", "inbox") as MapResult.Call
        assertEquals(listOf("archive_email", "snooze_email", "delete_email", "set_font", "buy", "water_plant", "book_trip"), fake.offered) // only available actions
        assertTrue(g.executor.execute(c, "inbox") is ExecResult.Done)
        // 2. unsure
        assertEquals(MapResult.Unsure(listOf("archive_email", "delete_email")), g.propose("deal with that email", "inbox"))
        // 3. no match
        assertEquals(MapResult.None, g.propose("order a pizza", "inbox"))
        // 4. ask (required date missing)
        assertEquals(MapResult.Ask("Missing: until. Try: today", "snooze_email", mapOf("email" to "newsletter"), listOf("until")), g.propose("snooze the newsletter", "inbox"))
        // 5. destructive confirm
        val d = g.propose("delete the invoice", "inbox") as MapResult.Call
        assertEquals("Delete an email: email invoice", g.executor.preview(d))
        assertEquals(ExecResult.NeedsConfirm, g.executor.execute(d, "inbox"))
        assertTrue(g.executor.execute(d, "inbox", confirmed = true) is ExecResult.Done)
        assertEquals(listOf("archive newsletter", "delete invoice"), log)
    }
}
