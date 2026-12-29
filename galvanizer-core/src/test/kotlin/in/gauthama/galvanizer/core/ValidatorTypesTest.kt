package `in`.gauthama.galvanizer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/**
 * Table-driven tests of the date, time, duration and number parsers and the validator, today fixed at Monday
 * 2026-11-30. Every case of the keyed-phrase probe is here (dates, numbers, validator rows), plus the new forms.
 * Each table reports all its failing rows at once.
 */
class ValidatorTypesTest {
    private val today = LocalDate.parse("2026-11-30") // a Monday
    private val uk = Locale.UK
    private val us = Locale.US

    private fun table(name: String, rows: List<Pair<String, Any?>>, f: (String) -> Any?) {
        val bad = rows.mapNotNull { (input, want) ->
            val got = runCatching { f(input) }.getOrElse { "threw $it" }
            if (got == want) null else "  '$input': expected <$want> but was <$got>"
        }
        assertEquals("$name: ${bad.size} of ${rows.size} rows wrong\n" + bad.joinToString("\n"), 0, bad.size)
    }

    // ---- dates (direction Future, day-first locale) ----
    private fun date(s: String, dir: DateDirection = DateDirection.Future, l: Locale = uk): String {
        val h = Dates.spans(s, today, l)
        if (h.isEmpty()) return Dates.unreadable(s.lowercase(), emptyList())?.let { "odd $it" } ?: "nothing"
        return h.joinToString(", ") { when (val r = Dates.resolve(it, today, dir)) { is Resolved.Ok -> r.value.toString(); is Resolved.Problem -> "ask: ${r.note}" + (if (r.options.isEmpty()) "" else " ${r.options}") } }
    }

    @Test fun dates_future() = table("dates", listOf(
        "today" to "2026-11-30", "tonight" to "2026-11-30", "tomorrow" to "2026-12-01", "tmrw" to "2026-12-01",
        "day after tomorrow" to "2026-12-02", "next week" to "2026-12-07", "in 3 days" to "2026-12-03", "in two weeks" to "2026-12-14",
        "in ten days" to "2026-12-10", "in twenty one days" to "2026-12-21", "in a month" to "2026-12-30",
        "2026-12-10" to "2026-12-10", "2026-02-30" to "ask: could not read '2026-02-30'",
        "3 december" to "2026-12-03", "december 3rd" to "2026-12-03", "dec 3" to "2026-12-03", "3rd of dec" to "2026-12-03",
        "dec 3, 2027" to "2027-12-03", "the 15th" to "2026-12-15", "the 30th" to "2026-11-30", "on the twelfth" to "2026-12-12",
        "twelfth of december" to "2026-12-12", "friday" to "2026-12-04", "on fri" to "2026-12-04", "next monday" to "2026-12-07",
        "mar 3" to "2027-03-03", "may 1" to "2027-05-01", "friday 9 am" to "2026-12-04", "tomorrow 18:00" to "2026-12-01",
        "2026-12-20 08:15" to "2026-12-20", "monday and friday" to "2026-12-07, 2026-12-04",
        // past references: asked under Future (they were silently read as future dates or used the model's value)
        "yesterday" to "ask: a past date is not allowed here", "last friday" to "ask: a past date is not allowed here",
        "3 days ago" to "ask: a past date is not allowed here", "2026-11-20" to "ask: a past date is not allowed here",
        // slashed, dashed, dotted: both parts 12 or below -> asked; else the locale's order
        "10/12/2026" to "ask: 10/12/2026: 10 December 2026 or 12 October 2026? [2026-12-10, 2026-10-12]",
        "10.12.2026" to "ask: 10.12.2026: 10 December 2026 or 12 October 2026? [2026-12-10, 2026-10-12]",
        "12/10" to "ask: 12/10: 12 October 2027 or 10 December 2026? [2027-10-12, 2026-12-10]",
        "12-07" to "ask: 12-07: 12 July 2027 or 7 December 2026? [2027-07-12, 2026-12-07]",
        "3/12" to "ask: 3/12: 3 December 2026 or 12 March 2027? [2026-12-03, 2027-03-12]",
        "25/12" to "2026-12-25", "5/5" to "2027-05-05", "25/12/26" to "2026-12-25",
        "12/25" to "ask: 12/25: 25 December 2026? [2026-12-25]", "32/13" to "ask: could not read '32/13'",
        // date words the parser cannot read
        "this weekend" to "odd weekend", "end of the month" to "odd end of the month", "christmas" to "odd christmas",
        "next month" to "odd next month", "in an hour" to "nothing", "19:00" to "nothing", "7 pm" to "nothing",
        "half past seven" to "nothing", "noon" to "nothing", "marketing 5 people" to "nothing",
    )) { date(it) }

    @Test fun dates_month_first_locale() = table("dates en-US", listOf(
        "12/25" to "2026-12-25", "25/12" to "ask: 25/12: 25 December 2026? [2026-12-25]",
        "10/12/2026" to "ask: 10/12/2026: 12 October 2026 or 10 December 2026? [2026-10-12, 2026-12-10]",
    )) { date(it, l = us) }

    @Test fun dates_past_and_nearest() {
        table("dates past", listOf("friday" to "2026-11-27", "last friday" to "2026-11-27", "yesterday" to "2026-11-29", "today" to "2026-11-30",
            "dec 3" to "2025-12-03", "the 15th" to "2026-11-15", "tomorrow" to "ask: a future date is not allowed here",
            "next friday" to "ask: a future date is not allowed here")) { date(it, DateDirection.Past) }
        table("dates nearest", listOf("friday" to "2026-11-27", "wednesday" to "2026-12-02", "thursday" to "2026-12-03",
            "yesterday" to "2026-11-29", "tomorrow" to "2026-12-01", "dec 3" to "2026-12-03")) { date(it, DateDirection.Nearest) }
    }

    // ---- times ----
    private fun time(s: String): String {
        val l = s.lowercase()
        Times.relative(l)?.let { return "odd $it" }
        val h = Times.spans(l)
        Times.unreadable(l, h.map { it.range })?.let { return "odd $it" }
        if (h.isEmpty()) return "nothing"
        return h.joinToString(", ") { when (val r = Times.resolve(it, l)) { is Resolved.Ok -> r.value.toString(); is Resolved.Problem -> "ask: ${r.note} ${r.options}" } }
    }

    @Test fun times() = table("times", listOf(
        "19:00" to "19:00", "07:30" to "07:30", "13:00" to "13:00", "7 pm" to "19:00", "7pm" to "19:00", "7:30 pm" to "19:30",
        "7.30pm" to "19:30", "7:30 p.m." to "19:30", "seven thirty pm" to "19:30", "seven pm" to "19:00", "9 am" to "09:00",
        "12 am" to "00:00", "12 pm" to "12:00", "noon" to "12:00", "midnight" to "00:00", "12 noon" to "12:00",
        "ten past 8 pm" to "20:10", "quarter to six pm" to "17:45",
        // no am/pm: the half of the day from the sentence, else asked
        "half past seven" to "ask: half past seven in the morning or the evening? [07:30, 19:30]",
        "half past seven tonight" to "19:30", "quarter to six" to "ask: quarter to six in the morning or the evening? [05:45, 17:45]",
        "quarter to six in the morning" to "05:45", "7 o'clock" to "ask: 7 o'clock in the morning or the evening? [07:00, 19:00]",
        "at 7" to "ask: 7 in the morning or the evening? [07:00, 19:00]", "at 7 in the evening" to "19:00",
        "tomorrow morning at 7" to "07:00", "at seven thirty" to "ask: seven thirty in the morning or the evening? [07:30, 19:30]",
        "7:30" to "ask: 7:30 in the morning or the evening? [07:30, 19:30]", "from 9 am to 5 pm" to "09:00, 17:00",
        // not times, or unreadable
        "at 5 people" to "nothing", "in 2 days" to "nothing", "an hour" to "nothing", "in an hour" to "odd in an hour",
        "in 30 minutes" to "odd in 30 minutes", "25:00" to "odd 25:00", "13 pm" to "odd 13 pm",
    )) { time(it) }

    // ---- durations (seconds) ----
    @Test fun durations() = table("durations", listOf(
        "30 minutes" to 1800L, "30 min" to 1800L, "30min" to 1800L, "an hour" to 3600L, "one hour" to 3600L, "half an hour" to 1800L,
        "1h30" to 5400L, "1h 30m" to 5400L, "2h" to 7200L, "two hours" to 7200L, "90 seconds" to 90L, "45s" to 45L, "1.5 hours" to 5400L,
        "an hour and a half" to 5400L, "two and a half hours" to 9000L, "2 hours 15 minutes" to 8100L, "an hour and 30 minutes" to 5400L,
        "a couple of hours" to 7200L, "quarter of an hour" to 900L, "a minute" to 60L, "3 days" to 259_200L, "twenty five minutes" to 1500L,
        "half past seven" to null, "7 pm" to null,
    )) { Durations.spans(it).singleOrNull()?.seconds }

    // ---- numbers ----
    @Test fun numbers() = table("numbers", listOf(
        "1,000" to 1000.0, "1,000,000" to 1_000_000.0, "2,50" to 2.0, "two and a half" to 2.5, "2 and a half" to 2.5, "a dozen" to 12.0,
        "half a dozen" to 6.0, "two dozen" to 24.0, "eight" to 8.0, "eleven" to 11.0, "nineteen" to 19.0, "twenty five" to 25.0,
        "ninety-nine" to 99.0, "one hundred and five" to 105.0, "a hundred" to 100.0, "twelve hundred" to 1200.0, "two thousand" to 2000.0,
        "a thousand" to 1000.0, "three thousand four hundred" to 3400.0, "eighty five percent" to 85.0, "80%" to 80.0, "4.5" to 4.5,
        "-3" to -3.0, "one hour" to 1.0, "90 minutes" to 90.0, "a plant" to null, "an hour" to null, "nothing" to null,
        "hundred rupees" to 100.0, "thousand" to 1000.0, "hundred and five" to 105.0, "one lakh" to 100_000.0, "a lakh" to 100_000.0,
        "one lakh fifty thousand" to 150_000.0, "two lakhs" to 200_000.0, "two crore" to 20_000_000.0,
        "one crore twenty lakh" to 12_000_000.0, "hundreds of plants" to null,
        "1 lakh" to 100_000.0, "2.5 lakh" to 250_000.0, "1,00,000" to 100_000.0, "12,34,567" to 1_234_567.0, "2 thousand" to 2000.0,
        "2 thousand 400 and 40" to 2440.0, "two thousand 400 and 40" to 2440.0, "two thousand four hundred and 40" to 2440.0,
        "2 thousand 4 hundred" to 2400.0, "1 lakh 50 thousand" to 150_000.0, "2000 and 40" to 2000.0,
    )) { Words.number(it) }

    // speech writes "100 rupees" as "hundred rupees"; the on-device model replied amount=thousand for it
    @Test fun validator_spokenAmount() = table("set_minutes", listOf(
        "I spent hundred rupees on auto yesterday|thousand" to "{minutes=100}",
        "I spent hundred rupees on auto yesterday|100" to "{minutes=100}",
        "paid two thousand five hundred for rent|2500" to "{minutes=2500}",
        "received one lakh fifty thousand|one lakh fifty thousand" to "{minutes=150000}",
        "I spent 1 lakh rupees on food yesterday|1,000" to "{minutes=100000}",
        "I spent ₹1,00,000 on food yesterday|1,00,000" to "{minutes=100000}",
        "I spent ₹1 lakh on food yesterday|1" to "{minutes=100000}",
    )) { val (sentence, value) = it.split("|"); v("set_minutes", sentence, value) }

    // ---- the validator: sentence + model value -> result ----
    private val log = ArrayList<String>()
    private val reg = galvanizer {
        screens("s")
        action("set_time", "Set a time") { time("time"); handler { log += "time ${it.time("time")}" } }
        action("set_minutes", "Set minutes") { number("minutes"); handler {} }
        action("set_date", "Set a date") { date("date"); handler { log += "date ${it.date("date")}" } }
        action("log_day", "Log a past day") { date("day", direction = DateDirection.Past); handler {} }
        action("snooze", "Snooze") { dateTime("until"); handler { log += "until ${it.dateTime("until")}" } }
        action("timer", "Start a timer") { duration("length"); handler { log += "length ${it.duration("length")}" } }
        action("water", "Water a plant") { text("plant"); date("on", required = false, default = "today"); time("at", required = false); handler {} }
    }
    private val a = reg.available("s")
    private fun v(action: String, sentence: String, value: String?, l: Locale = uk): String {
        val key = reg.action(action)!!.params.first().name
        val r = Validator.validate(MapResult.Call(action, if (value == null) emptyMap() else mapOf(key to value)), sentence, a, today, l)
        return when (r) {
            is MapResult.Call -> r.values.toString()
            is MapResult.Ask -> "ask ${r.question}" + (if (r.options.isEmpty()) "" else " ${r.options}")
            else -> r.toString()
        }
    }

    @Test fun validator_time() = table("set_time", listOf(
        "set it to 19:00|19:00" to "{time=19:00}", "at 7 pm|7 pm" to "{time=19:00}", "at 7 pm|19:00" to "{time=19:00}",
        "at half past seven|7:30" to "ask Missing: time (half past seven in the morning or the evening?). Try: 7 pm {time=[07:30, 19:30]}",
        "at half past seven|half past seven" to "ask Missing: time (half past seven in the morning or the evening?). Try: 7 pm {time=[07:30, 19:30]}",
        "at half past seven tonight|7:30" to "{time=19:30}", "at noon|12" to "{time=12:00}", "at midnight|midnight" to "{time=00:00}",
        "at quarter to six in the morning|5:45" to "{time=05:45}", "at 7:30 pm|7:30" to "{time=19:30}",
        "in an hour|an hour" to "ask Missing: time (could not read 'in an hour'). Try: 7 pm",
        "at 25:00|25:00" to "ask Missing: time (could not read '25:00'). Try: 7 pm",
        "set the time|7 pm" to "ask Missing: time. Try: 7 pm", // the model's value is not in the sentence
    )) { val (s, m) = it.split('|'); v("set_time", s, m) }

    @Test fun validator_number_probe_rows() = table("set_minutes", listOf(
        "for an hour|an hour" to "ask Missing: minutes. Try: 2", "for an hour|60" to "{minutes=60}", "for 1.5 hours|1.5" to "{minutes=90}", // 0.6.1: sentence first, the declared unit converts (was 1.5)
        // 0.6.1: a time of day is no number of minutes (was 19 and 7)
        "at 19:00|19:00" to "ask Missing: minutes. Try: 2", "half past seven|half past seven" to "ask Missing: minutes. Try: 2",
        "a dozen|a dozen" to "{minutes=12}", "1,000|1,000" to "{minutes=1000}", "two and a half|two and a half" to "{minutes=2.5}",
    )) { val (s, m) = it.split('|'); v("set_minutes", s, m) }

    @Test fun validator_date() = table("set_date", listOf(
        // a plain date given "friday 9 am" keeps the date (the action takes no time)
        "on friday at 9 am|friday" to "{date=2026-12-04}", "on friday at 9 am|friday 9 am" to "{date=2026-12-04}",
        "tomorrow 18:00|2026-12-01 18:00" to "{date=2026-12-01}", "in ten days|in ten days" to "{date=2026-12-10}",
        "date = 10/12/2026|10/12/2026" to "ask Missing: date (10/12/2026: 10 December 2026 or 12 October 2026?). Try: today {date=[2026-12-10, 2026-10-12]}",
        "date = 10/12/2026|2026-12-10" to "ask Missing: date (10/12/2026: 10 December 2026 or 12 October 2026?). Try: today {date=[2026-12-10, 2026-10-12]}",
        "on 12-07|2026-12-07" to "ask Missing: date (12-07: 12 July 2027 or 7 December 2026?). Try: today {date=[2027-07-12, 2026-12-07]}",
        "on 25/12|25/12" to "{date=2026-12-25}",
        "yesterday|2026-11-29" to "ask Missing: date (a past date is not allowed here). Try: today",
        "last friday|friday" to "ask Missing: date (a past date is not allowed here). Try: today",
        "this weekend|saturday" to "ask Missing: date (could not read 'weekend'). Try: today",
        "end of the month|2026-12-31" to "ask Missing: date (could not read 'end of the month'). Try: today",
        "on christmas|2026-12-25" to "ask Missing: date (could not read 'christmas'). Try: today",
        "on 2026-02-30|2026-02-30" to "ask Missing: date (could not read '2026-02-30'). Try: today",
        "set the date|2026-12-05" to "ask Missing: date. Try: today", // 0.6.1: no date in the sentence -> asked (was the model's value)
        "set the date|2026-11-20" to "ask Missing: date. Try: today", // ... but not a past one
    )) { val (s, m) = it.split('|'); v("set_date", s, m) }

    @Test fun validator_date_locale_and_direction() {
        assertEquals("ask Missing: date (25/12: 25 December 2026?). Try: today {date=[2026-12-25]}", v("set_date", "on 25/12", "25/12", us))
        assertEquals("{date=2026-12-25}", v("set_date", "on 12/25", "12/25", us))
        assertEquals("{day=2026-11-27}", v("log_day", "log friday", "friday"))
        assertEquals("ask Missing: day (a future date is not allowed here). Try: today", v("log_day", "log tomorrow", "tomorrow"))
    }

    @Test fun validator_date_time_never_drops_the_time() = table("snooze", listOf(
        "snooze until friday 9 am|friday 9 am" to "{until=2026-12-04T09:00}", "snooze until tomorrow 18:00|tomorrow 18:00" to "{until=2026-12-01T18:00}",
        "snooze until 2026-12-20 08:15|2026-12-20 08:15" to "{until=2026-12-20T08:15}", "snooze until 7 pm|7 pm" to "{until=2026-11-30T19:00}",
        "snooze until friday at 9 o'clock in the morning|friday 9" to "{until=2026-12-04T09:00}",
        "snooze until friday|friday" to "ask Missing: until (a time is needed). Try: friday 9 am",
        "snooze until friday 9|friday 9" to "ask Missing: until (a time is needed). Try: friday 9 am",
        "snooze until friday at half past seven|friday 7:30" to
            "ask Missing: until (half past seven in the morning or the evening?). Try: friday 9 am {until=[2026-12-04T07:30, 2026-12-04T19:30]}",
        "snooze until the weekend at 9 am|weekend 9 am" to "ask Missing: until (could not read 'weekend'). Try: friday 9 am",
        "snooze until yesterday at 9 am|yesterday 9 am" to "ask Missing: until (a past date is not allowed here). Try: friday 9 am",
        "snooze it in an hour|in an hour" to "ask Missing: until (could not read 'in an hour'). Try: friday 9 am",
        "snooze it|friday 9 am" to "ask Missing: until. Try: friday 9 am",
    )) { val (s, m) = it.split('|'); v("snooze", s, m) }

    @Test fun validator_duration() = table("timer", listOf(
        "timer for 30 minutes|30 minutes" to "{length=1800}", "timer for an hour|an hour" to "{length=3600}",
        "timer for half an hour|half an hour" to "{length=1800}", "timer for 1h30|1h30" to "{length=5400}",
        "timer for two hours|two hours" to "{length=7200}", "timer for 90 seconds|90 seconds" to "{length=90}",
        "timer for an hour and a half|1.5 hours" to "{length=5400}", "timer for 1:30|1:30" to "ask Missing: length (could not read '1:30'). Try: 30 minutes",
        "timer for a few minutes|a few minutes" to "ask Missing: length (could not read 'minutes'). Try: 30 minutes",
        "start a timer|10 minutes" to "ask Missing: length. Try: 30 minutes",
    )) { val (s, m) = it.split('|'); v("timer", s, m) }

    @Test fun optional_params_said_but_unusable_are_asked_not_dropped() {
        fun w(s: String, values: Map<String, String>) = Validator.validate(MapResult.Call("water", values), s, a, today, uk)
        assertEquals(MapResult.Call("water", mapOf("plant" to "fern", "on" to "2026-11-30")), w("water the fern", mapOf("plant" to "fern")))
        assertEquals(MapResult.Ask("Missing: on (could not read 'weekend'). Try: today", "water", mapOf("plant" to "fern"), listOf("on")),
            w("water the fern this weekend", mapOf("plant" to "fern")))
        assertEquals(MapResult.Ask("Missing: on (a past date is not allowed here). Try: today", "water", mapOf("plant" to "fern"), listOf("on")),
            w("water the fern yesterday", mapOf("plant" to "fern", "on" to "yesterday")))
        assertEquals(MapResult.Ask("Missing: at (7 in the morning or the evening?). Try: 7 pm", "water", mapOf("plant" to "fern", "on" to "2026-11-30"), listOf("at"),
            mapOf("at" to listOf("07:00", "19:00"))), w("water the fern at 7", mapOf("plant" to "fern")))
    }

    // ---- one answer to the question ----
    private fun fill(action: String, sentence: String, value: String?, answer: String): String? {
        val ask = Validator.validate(MapResult.Call(action, if (value == null) emptyMap() else mapOf(reg.action(action)!!.params.first().name to value)), sentence, a, today, uk) as MapResult.Ask
        return Validator.fill(ask, answer, a, today, uk)?.values?.toString()
    }

    @Test fun answers_fill_the_new_types() = table("fill", listOf(
        "set_time|at half past seven|7:30|in the evening" to "{time=19:30}", "set_time|at half past seven|7:30|morning" to "{time=07:30}",
        "set_time|at half past seven|7:30|7:30 pm" to "{time=19:30}", "set_time|at half past seven|7:30|later" to null,
        "set_time|set the time||at 6 pm" to "{time=18:00}",
        "set_date|date = 10/12/2026|10/12/2026|december" to "{date=2026-12-10}", "set_date|date = 10/12/2026|10/12/2026|the 10th of december" to "{date=2026-12-10}",
        "set_date|yesterday|yesterday|friday" to "{date=2026-12-04}", "set_date|yesterday|yesterday|last friday" to null,
        // 0.6.1: the answer keeps the date the sentence gave (was today 09:00, dropping friday)
        "snooze|snooze until friday|friday|9 am" to "{until=2026-12-04T09:00}", "snooze|snooze it||friday 9 am" to "{until=2026-12-04T09:00}",
        "snooze|snooze until friday at half past seven|friday 7:30|evening" to "{until=2026-12-04T19:30}", "snooze|snooze it||friday" to null,
        "timer|start a timer||an hour and a half" to "{length=5400}", "timer|start a timer||a few minutes" to null,
    )) { val (act, s, m, ans) = it.split('|'); fill(act, s, m.ifEmpty { null }, ans) }

    // ---- what the handler gets, and the preview ----
    @Test fun handlers_get_java_time_values_and_the_preview_shows_them() {
        val ex = Executor(reg)
        val snooze = MapResult.Call("snooze", mapOf("until" to "2026-12-04T09:00"))
        val timer = MapResult.Call("timer", mapOf("length" to "5400"))
        val time = MapResult.Call("set_time", mapOf("time" to "19:30"))
        listOf(snooze, timer, time).forEach { ex.execute(it, "s") }
        assertEquals(listOf("until ${LocalDateTime.of(2026, 12, 4, 9, 0)}", "length ${java.time.Duration.ofMinutes(90)}", "time ${LocalTime.of(19, 30)}"), log)
        assertEquals("Snooze: until 04-12-2026 09:00", ex.preview(snooze))
        assertEquals("Start a timer: length 1 h 30 min", ex.preview(timer))
        assertEquals("Set a date: date 04-12-2026", ex.preview(MapResult.Call("set_date", mapOf("date" to "2026-12-04"))))
        assertNull(reg.action("water")!!.param("at")!!.default)
    }

    // regression (phone, 2026-12-04): a format-2 "water_plant|name=?" leaves the item param out; it must be asked, not crash
    @Test fun item_left_out_by_the_model_is_asked() {
        val r = galvanizer {
            screens("s"); items("plant") { listOf("fern", "basil") }
            action("water_plant", "Water a plant") { item("name", "plant", label = "which plant"); date("when", required = false, default = "today"); handler {} }
        }.available("s")
        val ask = MapResult.Ask("ask", "water_plant", emptyMap(), listOf("name"))
        assertEquals(MapResult.Ask("Missing: which plant. Try: fern", "water_plant", mapOf("when" to "2026-11-30"), listOf("name")), Validator.validate(ask, "water the plant", r, today, uk))
        assertEquals(MapResult.Ask("Missing: which plant. Try: fern", "water_plant", mapOf("when" to "2026-11-30"), listOf("name")),
            Validator.validate(MapResult.Call("water_plant", emptyMap()), "water the plant", r, today, uk))
    }
}
