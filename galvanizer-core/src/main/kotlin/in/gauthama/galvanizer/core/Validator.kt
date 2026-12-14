package `in`.gauthama.galvanizer.core

import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/**
 * Checks a mapper result against the actions available on this screen and the sentence of the user.
 * Anything doubtful never becomes a call: an unknown or unavailable action -> None, a missing or bad required value -> Ask.
 *
 * Value rules:
 * - text: must appear in the sentence (whole words, case and punctuation ignored); a placeholder ("something", "it",
 *   "this", "that", "stuff", ...) is no value.
 * - date: read from the sentence first; the value of the model is used only when the sentence has no date.
 *   If the sentence has several dates (or the action has several date params), the model's value must match one of them.
 *   The param's [DateDirection] decides "friday" and whether a past (or future) date is allowed; a date-like word the
 *   parser cannot read ("weekend", "end of the month", "2026-02-30"), or a slashed date whose order is not clear
 *   ("10/12": both parts 12 or below; read in the [Locale]'s order otherwise), is asked.
 * - time, date-time, duration: read from the sentence only; the model's value only picks which one was meant when the
 *   sentence has several. A time without am/pm is asked (morning or evening?) unless the sentence says which; a
 *   date-time needs a time (a date alone is asked; a time alone is today); "in an hour" (relative to now) is asked.
 * - number: parsed from the value of the model (digits, "1,000", number words, "two and a half", "a dozen").
 * - choice: must match one of the declared options (a one-letter typo is allowed).
 * - item: must appear in the sentence and match exactly one of the app's current items of that kind ([matchItems]);
 *   the value becomes the item's canonical name. No match -> missing; two or more -> Unsure naming them.
 * Required params that are missing or bad are collected: Ask(action, values found, missing in declared order) with one
 * question naming all of them (with a note why, e.g. "a past date is not allowed here"). Optional params are not asked
 * when missing: they take their default, or stay out. An optional date, time, date-time or duration that the user did
 * say but that cannot be used as said (unreadable, past, ambiguous) is asked like a required one: never dropped silently.
 * Unknown keys are dropped.
 */
object Validator {
    /**
     * [now]: the time of day (the clock), or null for none. With a clock, a date-time that would be today at a time that
     * has already passed is asked (a time alone: "...has passed today, tomorrow?"); without one it is today as said.
     */
    fun validate(result: MapResult, sentence: String, available: List<ActionSpec>, today: LocalDate, locale: Locale = Locale.getDefault(),
                 now: LocalTime? = null): MapResult = when (result) {
        is MapResult.Call -> call(result, sentence, available, today, locale, now)
        is MapResult.Unsure -> result.candidates.filter { c -> available.any { it.name == c } }
            .let { if (it.isEmpty() && result.reason == null) MapResult.None else MapResult.Unsure(it, result.reason) }
        // A mapper's Ask that names an action (a format-2 model's "name|key=v|other=?"): its values are checked exactly
        // like a Call's, so nothing unchecked is kept for the answer. The params it marks missing are simply absent, so
        // the result is Ask(action, checked values, every missing required param in declared order); an unavailable
        // action -> None. If nothing required is missing after all (the model marked an optional param), it is a Call.
        is MapResult.Ask -> if (result.action == null) result else call(MapResult.Call(result.action, result.values), sentence, available, today, locale, now)
        MapResult.None -> result
    }

    /** "Missing: what to buy, when. Try: soap today"; a [notes] entry follows its param's label in brackets. */
    fun question(params: List<ParamSpec>, notes: Map<String, String> = emptyMap(), options: Map<String, List<String>> = emptyMap()): String =
        "Missing: " + params.joinToString(", ") { p ->
            val opts = options[p.name]?.takeIf { p.type is ParamType.Item || p.type is ParamType.Choice }
            val note = listOfNotNull(notes[p.name], opts?.let { "options: " + it.joinToString(", ") }).joinToString("; ")
            p.label + (if (note.isEmpty()) "" else " ($note)")
        } + ". Try: " + params.joinToString(" ") { p ->
            options[p.name]?.takeIf { p.type is ParamType.Item || p.type is ParamType.Choice }?.firstOrNull() ?: example(p)
        }

    /** An item param without a declared example uses the first current item. */
    private fun example(p: ParamSpec): String =
        (p.type as? ParamType.Item)?.takeIf { p.example == "<${p.label}>" }?.list?.invoke()?.firstOrNull() ?: p.example

    private val FILLER = setOf("the", "a", "an", "my", "our", "your")

    /**
     * Items matching [v]: an exact match (case and punctuation ignored) wins; 0.8.1: then the items whose whole title
     * stands in [v] (its words in a row), the longest only where one lies inside another ("the task buy milk": "buy milk",
     * not "milk"); otherwise every item whose words all match words of [v], or whose words contain all of [v]'s words
     * ("fern" -> "boston fern"). Two words match when equal, same stem, or one typo apart if the item word has 5 or more
     * letters ("basill" -> "basil"; "fen" never -> "fern").
     */
    fun matchItems(items: List<String>, v: String): List<String> {
        val nv = Words.words(v).joinToString(" ")
        if (nv.isEmpty()) return emptyList()
        items.filter { Words.words(it).joinToString(" ") == nv }.distinct().let { if (it.isNotEmpty()) return it }
        val words = Words.words(v)
        longestSaid(items, words.indices.map { words[it] to it..it }).let { if (it.isNotEmpty()) return it.map { it.first }.distinct() }
        val vw = Words.words(v).filter { it !in FILLER }
        if (vw.isEmpty()) return emptyList()
        fun wm(a: String, w: String) = a == w || Words.stem(a) == Words.stem(w) || (w.length >= 5 && Words.close(a, w))
        return items.filter { item ->
            val iw = Words.words(item)
            iw.isNotEmpty() && (iw.all { w -> vw.any { wm(it, w) } } || vw.all { a -> iw.any { wm(a, it) } })
        }.distinct()
    }

    /**
     * 0.8.1: the items whose whole title stands in [words] (normalized words with their places), as (item, place); a
     * title inside a longer one said at the same place is dropped ("milk" inside "buy milk"). [keep]: which places count.
     */
    private fun longestSaid(items: List<String>, words: List<Pair<String, IntRange>>, keep: (IntRange) -> Boolean = { true }): List<Pair<String, IntRange>> {
        val ws = words.map { it.first }
        val said = items.distinct().flatMap { item ->
            val iw = Words.words(item)
            if (iw.isEmpty() || iw.size > ws.size) emptyList()
            else (0..ws.size - iw.size).filter { i -> iw.indices.all { ws[i + it] == iw[it] } }
                .map { i -> item to (words[i].second.first..words[i + iw.size - 1].second.last) }
        }.filter { keep(it.second) }
        return said.filter { (item, r) -> said.none { (o, r2) -> o != item && r2.first <= r.first && r.last <= r2.last && r2.last - r2.first > r.last - r.first } }
    }

    /**
     * 0.8.1: the options when an item answer matches nothing: the items sharing a word with [answer] (same word, stem, or
     * one typo apart as in [matchItems]), [generic] words ("the", "a", the kind, the action's noun) not counted; every
     * item when none shares a word.
     */
    internal fun narrow(items: List<String>, answer: String, generic: Set<String>): List<String> {
        val aw = Words.words(answer).filter { it !in generic && Words.stem(it) !in generic }
        if (aw.isEmpty()) return items
        val hit = items.filter { item ->
            Words.words(item).any { w -> w !in generic && aw.any { a -> a == w || Words.stem(a) == Words.stem(w) || (w.length >= 5 && Words.close(a, w)) } }
        }
        return hit.ifEmpty { items }
    }

    /** Words that name no item: fillers, prepositions, [p]'s kind and label, and the action's noun ("complete_task": task). */
    private fun generic(p: ParamSpec, action: String) =
        FILLER + ITEM_LEAD + ITEM_PREP + kindStems(p) + Words.words(action.replace('_', ' ')).drop(1).flatMap { listOf(it, Words.stem(it)) }

    /** The sentence, read once for every date, time and duration in it. */
    private class Ctx(sentence: String, val today: LocalDate, val locale: Locale, val now: LocalTime? = null) {
        val s = sentence.lowercase().replace('\u2019', '\'')
        val dates by lazy { Dates.spans(s, today, locale) }
        val times by lazy { Times.spans(s) }
        val durations by lazy { Durations.spans(s) }
        val dateOdd by lazy { Dates.unreadable(s, dates.map { it.range }) }
        val timeOdd by lazy { Times.relative(s) ?: Times.unreadable(s, times.map { it.range }) }
        val durOdd by lazy { Durations.unreadable(s, durations.map { it.range }) }
        /** Numbers outside the sentence's dates, times and durations. */
        val numbers by lazy { Words.numberSpans(mask(s, dates.map { it.range } + times.map { it.range } + durations.map { it.range })) }
        fun time(h: TimeHit) = Times.resolve(h, s)
    }

    /**
     * A value, or missing; a missing one with a [note] is asked even when optional (the user said something unusable).
     * [partial]: the part of a date-time already known (a date "2026-12-04" or a time "09:00"), kept for the answer.
     */
    private sealed interface Got {
        data class Val(val v: String) : Got
        data class Miss(val note: String? = null, val options: List<String> = emptyList(), val partial: String? = null) : Got
    }
    private fun <T> Resolved<T>.got(show: (T) -> String): Got = when (this) {
        is Resolved.Ok -> Got.Val(show(value))
        is Resolved.Problem -> Got.Miss(note, options)
    }
    private fun <T> Resolved<T>.ok(): T? = (this as? Resolved.Ok)?.value

    /**
     * Which of the sentence's [hits] the param gets: the only one when it is the only param of its kind, else the one
     * whose value equals the model's ([model]) or whose words the model's value contains. Each hit goes to one param.
     */
    private fun <H, V> pick(hits: List<H>, used: Set<Int>, only: Boolean, raw: String, value: (H) -> V?, model: V?, text: (H) -> String): Int? {
        if (hits.isEmpty()) return null
        if (hits.size == 1 && only) return if (0 in used) null else 0
        val free = hits.indices.filter { it !in used }
        if (model != null) free.filter { value(hits[it]) == model }.singleOrNull()?.let { return it }
        if (raw.isBlank()) return null
        val k = Words.spanKey(raw)
        return free.filter { Words.spanKey(text(hits[it])) in k }.singleOrNull()
    }

    private fun dateParam(dir: DateDirection, raw: String, c: Ctx, only: Boolean, used: MutableSet<Int>): Got {
        c.dateOdd?.let { return Got.Miss("could not read '$it'") }
        val model = if (raw.isEmpty()) null else Dates.spans(raw, c.today, c.locale).firstOrNull()
        // no date-like words in the sentence: no date (asked if required, the default or nothing if optional); the
        // model's value is not used (0.6.1: before, a date the model made up was taken)
        if (c.dates.isEmpty()) return Got.Miss()
        val i = pick(c.dates, used, only, raw, { Dates.resolve(it, c.today, dir).ok() }, model?.let { Dates.resolve(it, c.today, dir).ok() }, { it.text })
            ?: return Got.Miss()
        used += i
        return Dates.resolve(c.dates[i], c.today, dir).got { it.toString() }
    }

    private fun timeParam(raw: String, c: Ctx, only: Boolean, used: MutableSet<Int>): Got {
        c.timeOdd?.let { return Got.Miss("could not read '$it'") }
        val model = Times.spans(raw).firstOrNull()?.let { Times.resolve(it, raw.lowercase()).ok() }
        val i = pick(c.times, used, only, raw, { c.time(it).ok() }, model, { it.text }) ?: return Got.Miss()
        used += i
        return c.time(c.times[i]).got { it.toString() }
    }

    private fun dateTimeParam(dir: DateDirection, raw: String, c: Ctx, only: Boolean, usedD: MutableSet<Int>, usedT: MutableSet<Int>): Got {
        (c.dateOdd ?: c.timeOdd)?.let { return Got.Miss("could not read '$it'") }
        val md = Dates.spans(raw, c.today, c.locale).firstOrNull()?.let { Dates.resolve(it, c.today, dir).ok() }
        fun pickDate() = pick(c.dates, usedD, only, raw, { Dates.resolve(it, c.today, dir).ok() }, md, { it.text })
        if (c.times.isEmpty()) {
            if (c.dates.isEmpty()) return Got.Miss()
            // a date without a time: asked for the time, the date kept for the answer
            val di = pickDate() ?: return Got.Miss("a time is needed")
            usedD += di
            return when (val d = Dates.resolve(c.dates[di], c.today, dir)) {
                is Resolved.Ok -> Got.Miss("a time is needed", partial = d.value.toString())
                is Resolved.Problem -> Got.Miss(d.note + "; a time is needed")
            }
        }
        val mt = Times.spans(raw).firstOrNull()?.let { Times.resolve(it, raw.lowercase()).ok() }
        val ti = pick(c.times, usedT, only, raw, { c.time(it).ok() }, mt, { it.text }) ?: return Got.Miss()
        val di = if (c.dates.isEmpty()) null else pickDate() ?: return Got.Miss()
        usedT += ti; di?.let { usedD += it }
        val date = if (di == null) Resolved.Ok(c.today) else Dates.resolve(c.dates[di], c.today, dir)
        val time = c.time(c.times[ti])
        return when {
            date is Resolved.Problem && time is Resolved.Problem -> Got.Miss(date.note + "; " + time.note)
            date is Resolved.Problem -> Got.Miss(date.note, partial = time.ok()?.toString())
            time is Resolved.Problem -> Got.Miss(time.note, time.options.map { "${date.ok()}T$it" }, partial = date.ok()?.toString())
            else -> passed(date.ok()!!, time.ok()!!, dateSaid = di != null, dir, c.today, c.now) ?: Got.Val("${date.ok()}T${time.ok()}")
        }
    }

    /**
     * With a clock ([now]) and a Future direction, a date-time today at a time already passed is asked: a time alone
     * ("at 9 am") asks whether tomorrow is meant (option: tomorrow at that time; the time is kept), "today at 9 am" asks
     * for another time (the date is kept). Null when it is fine.
     */
    private fun passed(date: LocalDate, time: LocalTime, dateSaid: Boolean, dir: DateDirection, today: LocalDate, now: LocalTime?): Got.Miss? {
        if (now == null || dir != DateDirection.Future || date != today || !time.isBefore(now.withSecond(0).withNano(0))) return null
        return if (dateSaid) Got.Miss("$time today has already passed", partial = date.toString())
        else Got.Miss("$time has already passed today: tomorrow?", listOf("${today.plusDays(1)}T$time"), partial = time.toString())
    }

    /**
     * Sentence first: the sentence's numbers (outside its dates, times and durations) are the values. The model's value
     * picks one of them; when it matches none and this is the only number param, the sentence's single number is used
     * ("ninety" -> 90 even if the model said 9). No number in the sentence: a duration converts only to a unit the param
     * declares in its name or label ("minutes": "for an hour" -> 60); otherwise missing.
     */
    private fun numberParam(p: ParamSpec, raw: String, c: Ctx, only: Boolean, used: MutableSet<Int>): Got {
        val model = if (raw.isEmpty()) null else Words.number(raw)
        val nums = c.numbers
        if (nums.isNotEmpty()) {
            val free = nums.indices.filter { it !in used }
            val i = model?.let { m -> free.firstOrNull { nums[it].second == m } ?: free.singleOrNull()?.takeIf { only } } ?: return Got.Miss()
            used += i
            return Got.Val(Words.fmt(nums[i].second))
        }
        if (model == null) return Got.Miss()
        val unit = unitOf(p) ?: return Got.Miss()
        val d = c.durations.singleOrNull() ?: return Got.Miss()
        return Got.Val(Words.fmt(d.seconds.toDouble() / unit))
    }

    /** Seconds per unit a number param declares in its name or label ("minutes", "hours", ...), or null. */
    private fun unitOf(p: ParamSpec): Long? {
        val ws = Words.words(p.name.replace('_', ' ') + " " + p.label)
        return when {
            ws.any { it in setOf("seconds", "second", "secs", "sec") } -> 1L
            ws.any { it in setOf("minutes", "minute", "mins", "min") } -> 60L
            ws.any { it in setOf("hours", "hour", "hrs", "hr") } -> 3600L
            ws.any { it in setOf("days", "day") } -> 86_400L
            else -> null
        }
    }

    private fun durationParam(raw: String, c: Ctx, only: Boolean, used: MutableSet<Int>): Got {
        c.durOdd?.let { return Got.Miss("could not read '$it'") }
        val model = Durations.spans(raw).firstOrNull()?.seconds
        val i = pick(c.durations, used, only, raw, { it.seconds }, model, { it.text }) ?: return Got.Miss()
        used += i
        val sec = c.durations[i].seconds
        return if (sec <= 0) Got.Miss("a duration must be longer than zero") else Got.Val(sec.toString())
    }

    private fun call(c: MapResult.Call, sentence: String, available: List<ActionSpec>, today: LocalDate, locale: Locale, now: LocalTime?): MapResult {
        val action = available.firstOrNull { it.name == c.action } ?: return MapResult.None
        val given = c.values.mapKeys { it.key.trim().lowercase() }.mapValues { it.value.trim() }
        val out = LinkedHashMap<String, String>()
        val missing = ArrayList<ParamSpec>()
        val notes = LinkedHashMap<String, String>()
        val options = LinkedHashMap<String, List<String>>()
        val partial = LinkedHashMap<String, String>()
        val ctx = Ctx(sentence, today, locale, now)
        val usedD = HashSet<Int>(); val usedT = HashSet<Int>(); val usedDur = HashSet<Int>(); val usedN = HashSet<Int>()
        fun only(t: ParamType) = action.params.count { it.type == t } == 1
        fun raw(p: ParamSpec) = given[p.name.lowercase()].orEmpty()
        val got = HashMap<String, Got>()
        // 1) parsed from the sentence: dates, times, date-times, durations, numbers
        for (p in action.params) got[p.name] = when (p.type) {
            ParamType.Date -> dateParam(p.direction, raw(p), ctx, only(ParamType.Date) && action.params.none { it.type == ParamType.DateTime }, usedD)
            ParamType.Time -> timeParam(raw(p), ctx, only(ParamType.Time) && action.params.none { it.type == ParamType.DateTime }, usedT)
            ParamType.DateTime -> dateTimeParam(p.direction, raw(p), ctx, only(ParamType.DateTime) && action.params.none { it.type == ParamType.Date || it.type == ParamType.Time }, usedD, usedT)
            ParamType.Duration -> durationParam(raw(p), ctx, only(ParamType.Duration), usedDur)
            ParamType.Number -> numberParam(p, raw(p), ctx, only(ParamType.Number), usedN)
            else -> continue
        }
        // the sentence's spans used by a value: their words belong to no other param (0.7.0)
        val used = ArrayList<IntRange>()
        usedD.forEach { used += ctx.dates[it].range }; usedT.forEach { used += ctx.times[it].range }; usedDur.forEach { used += ctx.durations[it].range }
        // 2) choices, 3) items, 4) texts
        val textSpans = action.params.filter { it.type == ParamType.Text }.mapNotNull { p -> clean(raw(p)).takeIf { it.isNotEmpty() }?.let { textSpan(ctx.s, it) } }
        for (p in action.params.filter { it.type is ParamType.Choice }) got[p.name] = choiceParam(p, raw(p), ctx, used, textSpans)
        for (p in action.params.filter { it.type is ParamType.Item }) got[p.name] = itemParam(p, raw(p), ctx, used, textSpans, action.name)
        for (p in action.params.filter { it.type == ParamType.Text }) got[p.name] = textParam(raw(p), sentence, ctx, used)
        for (p in action.params) {
            val g = got.getValue(p.name)
            when {
                g is Got.Val -> out[p.name] = g.v
                (g as Got.Miss).note != null -> {
                    missing += p; notes[p.name] = g.note!!
                    if (g.options.isNotEmpty()) options[p.name] = g.options
                    g.partial?.let { partial[p.name] = it }
                }
                p.required -> { missing += p; g.partial?.let { partial[p.name] = it } }
                p.default != null -> defaultValue(p, today)?.let { out[p.name] = it }
            }
        }
        // requires: a dependent value the user gave (not its default) asks for the value it needs
        for ((d, n) in action.requires) {
            val dp = action.param(d) ?: continue
            val np = action.param(n) ?: continue
            if (d in out && out[d] != dp.default && n !in out && missing.none { it.name == n }) { missing += np; notes[n] = "needed for the ${dp.label}" }
        }
        missing.sortBy { action.params.indexOf(it) }
        if (missing.isNotEmpty()) return MapResult.Ask(question(missing, notes, options), action.name, out, missing.map { it.name }, options, partial)
        return MapResult.Call(action.name, out)
    }

    private val TOKEN = Regex("[\\p{L}\\p{N}']+")
    private fun overlaps(a: IntRange, b: IntRange) = a.first <= b.last && b.first <= a.last

    /**
     * Where the model's text value [v] stands in [s] (0.7.1): its words in a row, or else its words in order with at most
     * 3 other words between its first and last ("buy shoes" in "buy work shoes"); null when neither.
     */
    private fun textSpan(s: String, v: String): IntRange? {
        occurrence(s, v)?.let { return it }
        val ws = TOKEN.findAll(v.lowercase().replace('’', '\'')).map { it.value }.toList()
        if (ws.isEmpty()) return null
        val toks = TOKEN.findAll(s).toList()
        var i = 0; var first = -1; var last = -1
        for (w in ws) {
            while (i < toks.size && toks[i].value != w) i++
            if (i == toks.size) return null
            if (first < 0) first = i
            last = i++
        }
        return if (last - first + 1 > ws.size + 3) null else toks[first].range.first..toks[last].range.last
    }

    /** Where [v]'s words stand in [s] (lowercase), as whole words in a row; null when they do not. */
    private fun occurrence(s: String, v: String): IntRange? {
        val ws = TOKEN.findAll(v.lowercase().replace('\u2019', '\'')).map { Regex.escape(it.value) }.toList()
        if (ws.isEmpty()) return null
        return Regex("(?<![\\p{L}\\p{N}'])" + ws.joinToString("[^\\p{L}\\p{N}']+") + "(?![\\p{L}\\p{N}'])").find(s)?.range
    }

    /**
     * A choice (0.7.0): the model's value matched against the options, their labels and aliases; if it matches none, an
     * option phrase said in the sentence (whole words, outside [used] spans, one option only); else a value the user
     * said (in the sentence, not part of a date or time) that matches nothing is asked, with the options. A value the
     * model made up (not in the sentence) or one inside a date or time ("10 am") is ignored.
     * 0.7.1: an option phrase inside the model's text value is the text's word ("read the daily news"), not this choice,
     * unless the user marked it: a phrase of two or more words ("every week") or the param's own word just before it
     * ("repeat daily").
     */
    private fun choiceParam(p: ParamSpec, raw: String, c: Ctx, used: MutableList<IntRange>, texts: List<IntRange>): Got {
        val t = p.type as ParamType.Choice
        val r = clean(raw).lowercase()
        val occ = if (r.isEmpty()) null else occurrence(c.s, r)
        val inUsed = occ != null && used.any { overlaps(it, occ) }
        val marks = (Words.words(p.name) + Words.words(p.label)).map(Words::stem).toSet()
        val toks = TOKEN.findAll(c.s).toList()
        fun marked(rg: IntRange, ph: String): Boolean {
            if (ph.trim().contains(' ')) return true
            val before = toks.lastOrNull { it.range.last < rg.first } ?: return false
            return Words.stem(before.value) in marks
        }
        fun ownWords(rg: IntRange, ph: String) = texts.none { it.first <= rg.first && rg.last <= it.last } || marked(rg, ph)
        repeatStyle(p, t, c, toks, used, texts, marks)?.let { return it }
        // 0.7.2: an option said with a word that turns it into another value ("non metric", "every other week") is asked
        for (o in t.options) for (ph in t.phrases(o)) {
            val rg = occurrence(c.s, ph) ?: continue
            if (used.any { overlaps(it, rg) }) continue
            val before = toks.lastOrNull { it.range.last < rg.first } ?: continue
            if (before.value !in MODIFIERS || c.s.substring(before.range.last + 1, rg.first).any { it in ",.;:!?" }) continue
            val span = before.range.first..rg.last
            used += span
            return Got.Miss("'${c.s.substring(span)}' is not one of them", t.options.map(t::label))
        }
        val modelOption = if (r.isEmpty()) null else choice(t, r, CHOICE_EXTRA + marks)
        if (modelOption != null) {
            val hits = t.phrases(modelOption).mapNotNull { ph -> occurrence(c.s, ph)?.let { ph to it } }
            val ok = hits.firstOrNull { (ph, rg) -> ownWords(rg, ph) }
            if (ok != null) { used += ok.second; return Got.Val(modelOption) }
            if (hits.isEmpty()) return Got.Val(modelOption) // a fixed option the model gave, not said as such
            // said only as a word of the text, unmarked: not this choice
        }
        val said = t.options.mapNotNull { o ->
            t.phrases(o).mapNotNull { ph -> occurrence(c.s, ph)?.takeIf { rg -> used.none { overlaps(it, rg) } && ownWords(rg, ph) } }
                .maxByOrNull { it.last - it.first }?.let { o to it }
        }
        val best = said.filter { (_, rg) -> said.all { (_, o2) -> o2.first >= rg.first && o2.last <= rg.last } }
        if (best.size == 1) { used += best[0].second; return Got.Val(best[0].first) }
        if (modelOption == null && occ != null && !inUsed && r != "?" && !Words.isPlaceholder(r)) return Got.Miss("'$r' is not one of them", t.options.map(t::label))
        return Got.Miss()
    }

    /** Words before an option that make it another value: "non metric", "not serif", "every other week". */
    private val MODIFIERS = setOf("non", "not", "no", "other", "un", "anti", "semi", "half", "except", "without", "alternate")

    /** Words that end a repeat-style phrase ("every week from saturday", "repeat daily, in the work category"). */
    private val PHRASE_STOP = setOf("from", "starting", "at", "on", "in", "into", "until", "till", "for", "and", "by", "with", "to",
        "under", "then", "but", "beginning")

    /**
     * 0.7.2: a repeat-style phrase in the sentence, for a choice whose labels share a lead word ("Every day", "Every
     * week": "every") or after the param's own word ("repeat"): the lead and up to 4 words after it, up to a comma, a
     * used span (a date or time) or a connector. Its first words name an option exactly (an option, label or alias:
     * "every week", "repeat daily") -> that option; else it is asked with the options ("every other week", "every two
     * weeks", "repeat fortnightly"), whatever the model gave; never a loose match. Either way the phrase is used: no item
     * or text takes its words. A phrase inside the model's text value counts only after the param's own word or with a
     * unit word of the labels ("week"): "buy every flavour" is the title's. null: no such phrase.
     */
    private fun repeatStyle(p: ParamSpec, t: ParamType.Choice, c: Ctx, toks: List<MatchResult>, used: MutableList<IntRange>,
                            texts: List<IntRange>, marks: Set<String>): Got? {
        val multi = t.options.flatMap { o -> t.phrases(o).map { Words.words(it) } }.filter { it.size >= 2 }
        val leads = multi.groupBy { it[0] }.filterValues { it.size >= 2 }.keys
        if (leads.isEmpty()) return null
        val units = multi.flatMap { it.drop(1) }.map(Words::stem).toSet()
        val phrases = t.options.flatMap { o -> t.phrases(o).map { Words.words(it).joinToString(" ") to o } }
        fun free(i: Int) = used.none { overlaps(it, toks[i].range) }
        fun gapBreaks(i: Int) = c.s.substring(toks[i - 1].range.last + 1, toks[i].range.first).any { it in ",.;:!?" }
        var k = 0
        while (k < toks.size) {
            val w = toks[k].value
            val own = Words.stem(w) in marks
            if (!free(k) || (w !in leads && !own)) { k++; continue }
            val after = ArrayList<Int>()
            var a = k + 1
            while (a < toks.size && after.size < 4 && free(a) && !gapBreaks(a) && toks[a].value !in PHRASE_STOP) after += a++
            if (after.isEmpty()) { k++; continue }
            val ws = (if (own) after else listOf(k) + after)
            val words = ws.map { toks[it].value }
            val span = toks[k].range.first..toks[ws.last()].range.last
            val inText = texts.any { it.first <= span.first && span.last <= it.last }
            if (inText && !own && words.none { Words.stem(it) in units }) { k++; continue }
            // the longest first words naming an option exactly
            val hit = (words.size downTo 1).firstNotNullOfOrNull { n -> phrases.firstOrNull { it.first == words.take(n).joinToString(" ") }?.let { n to it.second } }
            if (hit != null) {
                used += toks[k].range.first..toks[ws[hit.first - 1]].range.last
                return Got.Val(hit.second)
            }
            used += span
            return Got.Miss("'${c.s.substring(toks[ws.first()].range.first..span.last)}' is not one of them", t.options.map(t::label))
        }
        return null
    }

    private val ITEM_LEAD = setOf("the", "a", "an", "my", "our", "your", "this", "that")
    private val ITEM_PREP = setOf("in", "into", "to", "under", "from", "for", "on", "at", "with")

    /** The words naming an item's kind: the kind and the label ("category", "categories"). */
    private fun kindStems(p: ParamSpec) = (Words.words((p.type as ParamType.Item).kind) + Words.words(p.label)).map(Words::stem).toSet()

    /**
     * An item (0.7.0). The model's value, unless it lies in a used span (a date, time or choice: "friday", "week") or
     * inside the model's text value without the kind next to it ("call the dentist"); else, when the user named the kind
     * ("in the travel category", "in category work"), the words next to it. One match: the item. Several: asked with
     * those as options. None: asked with every current item as options (never a new item). The words, with the kind,
     * a leading "the" and a preposition, are used (not part of a text value).
     */
    private fun itemParam(p: ParamSpec, raw: String, c: Ctx, used: MutableList<IntRange>, texts: List<IntRange>, action: String): Got {
        val list = (p.type as ParamType.Item).list()
        val kind = kindStems(p)
        val toks = TOKEN.findAll(c.s).toList()
        fun isKind(i: Int) = i in toks.indices && Words.stem(toks[i].value.replace("'", "")) in kind
        fun free(i: Int) = used.none { overlaps(it, toks[i].range) }
        var said: Pair<String, IntRange>? = null
        val r = clean(raw)
        if (r.isNotEmpty() && r != "?" && !Words.isPlaceholder(r)) occurrence(c.s, r)?.let { occ ->
            val first = toks.indexOfFirst { it.range.first >= occ.first }; val last = toks.indexOfLast { it.range.last <= occ.last }
            val kindNext = isKind(last + 1) || isKind(first - 1)
            val inUsed = used.any { overlaps(it, occ) }
            val inText = !kindNext && texts.any { it.first <= occ.first && occ.last <= it.last }
            if (!inUsed && !inText) said = r to occ
        }
        if (said == null) {
            // the user named the kind: up to 3 words before it ("the travel category"), or after "in category"
            for (k in toks.indices.filter { isKind(it) && free(it) }) {
                var j = k - 1
                val before = ArrayList<Int>()
                while (j >= 0 && before.size < 3 && toks[j].value !in ITEM_LEAD && toks[j].value !in ITEM_PREP && free(j)) before.add(0, j--)
                val after = ArrayList<Int>()
                if (before.isEmpty() && k > 0 && toks[k - 1].value in ITEM_PREP) {
                    var a = k + 1
                    while (a < toks.size && after.size < 3 && toks[a].value !in ITEM_LEAD && toks[a].value !in ITEM_PREP && free(a)) after += a++
                }
                val ws = before.ifEmpty { after }
                if (ws.isEmpty()) continue
                // nearest words first that match ("task shopping category" -> "shopping")
                val pick = (ws.indices).map { i -> if (before.isNotEmpty()) ws.subList(i, ws.size) else ws.subList(0, ws.size - i) }
                    .firstOrNull { sub -> matchItems(list, sub.joinToString(" ") { toks[it].value }).isNotEmpty() } ?: ws
                said = pick.joinToString(" ") { toks[it].value } to (toks[pick.first()].range.first..toks[pick.last()].range.last)
                break
            }
        }
        var (name, occ) = said ?: return Got.Miss()
        // 0.8.1: the whole titles said at the value's place: a title equal to the value's words wins; else the longest
        // ("buy milk" over "milk", also when the model gave only "milk"); several, none inside another: asked with those
        val whole = longestSaid(list, toks.flatMap { t -> Words.words(t.value).map { it to t.range } }) { r -> overlaps(r, occ) && used.none { overlaps(it, r) } }
        val wholeItems = whole.map { it.first }.distinct()
        val exact = whole.filter { (_, r) -> Words.words(c.s.substring(r)) == Words.words(c.s.substring(occ)) }.map { it.first }.distinct()
        // a value word the title does not have ("old work" for "Work") is not settled here: asked below, as in 0.7.2
        val pick = (exact.singleOrNull() ?: wholeItems.singleOrNull())?.takeIf { extraWords(name, it, kind).isEmpty() }
        if (pick == null && wholeItems.size > 1) {
            whole.forEach { used += it.second }
            return Got.Miss("which one: '$name'", wholeItems)
        }
        if (pick != null) { val r = whole.first { it.first == pick }.second; name = pick; occ = minOf(r.first, occ.first)..maxOf(r.last, occ.last) }
        // the item's words with the kind next to them, a leading "the" and a preposition
        var a = toks.indexOfFirst { it.range.first >= occ.first }; var b = toks.indexOfLast { it.range.last <= occ.last }
        if (isKind(b + 1)) b++
        if (isKind(a - 1)) a--
        if (a - 1 >= 0 && toks[a - 1].value in ITEM_LEAD) a--
        if (a - 1 >= 0 && toks[a - 1].value in ITEM_PREP) a--
        used += toks[a].range.first..toks[b].range.last
        val hits = matchItems(list, name)
        if (hits.size == 1) {
            // 0.7.2: "old work" is not "Work": a word of the value that the item does not have asks, with the item first
            if (extraWords(name, hits[0], kind).isEmpty()) return Got.Val(hits[0])
            return Got.Miss("no exact match for '$name'", hits + (list - hits.toSet()))
        }
        if (list.isEmpty()) return Got.Miss()
        if (hits.size > 1) return Got.Miss("which one: '$name'", hits)
        return Got.Miss("no match for '$name'", narrow(list, name, generic(p, action)))
    }

    /** The words of [value] that [item] does not have (fillers, the kind and prepositions not counted). */
    private fun extraWords(value: String, item: String, kind: Set<String>): List<String> {
        val iw = Words.words(item)
        return Words.words(value).filter { a -> a !in FILLER && Words.stem(a) !in kind && a !in ITEM_PREP &&
            iw.none { w -> a == w || Words.stem(a) == Words.stem(w) || (w.length >= 5 && Words.close(a, w)) } }
    }

    private val TEXT_EDGE = setOf("at", "on", "in", "into", "to", "for", "by", "from", "every", "each", "the", "a", "an", "of", "and",
        "starting", "repeat", "repeating", "with", "under")

    /**
     * A text value (0.7.0): as before (in the sentence, not a placeholder), then without the words of [used] spans (a
     * date, time, item or choice: "stretch today" -> "stretch"), and without connectors left hanging at either end
     * ("call mom at" -> "call mom"). Nothing left -> missing.
     */
    private fun textParam(raw: String, sentence: String, c: Ctx, used: List<IntRange>): Got {
        val v = value(ParamType.Text, raw, sentence) ?: return Got.Miss()
        val occ = occurrence(c.s, v) ?: return Got.Val(v)
        val toks = TOKEN.findAll(c.s).filter { it.range.first >= occ.first && it.range.last <= occ.last }.toList()
        val keep = toks.indices.filter { i -> used.none { overlaps(it, toks[i].range) } }
        if (keep.size == toks.size) return Got.Val(v)
        val k = keep.dropWhile { toks[it].value in TEXT_EDGE }.dropLastWhile { toks[it].value in TEXT_EDGE }
        val sb = StringBuilder()
        for ((n, i) in k.withIndex()) {
            if (n > 0) sb.append(if (k[n - 1] == i - 1) sentence.substring(toks[i - 1].range.last + 1, toks[i].range.first) else " ")
            sb.append(sentence.substring(toks[i].range))
        }
        val t = clean(sb.toString())
        return if (t.isEmpty() || Words.isPlaceholder(t)) Got.Miss() else Got.Val(t)
    }

    internal fun defaultValue(p: ParamSpec, today: LocalDate): String? = if (p.default == null) null else when (p.type) {
        ParamType.Date -> Dates.find(p.default!!, today)?.toString()
        ParamType.Number -> Words.number(p.default!!)?.let(Words::fmt)
        ParamType.Time -> Times.spans(p.default!!).firstOrNull()?.let { Times.resolve(it, p.default.lowercase()).ok() }?.toString()
        ParamType.Duration -> Durations.spans(p.default!!).firstOrNull()?.seconds?.toString()
        else -> p.default
    }

    /**
     * 0.8.0, guided mode: one [answer] for one [field] of [action], read by the field's type alone (no model). [known]:
     * the values so far. [options] and [partial]: from the last [FieldResult.Again] (or the first sentence's Ask) for this
     * field, so "evening" picks a reading and a time keeps the known date; [followUp]: that Again was already a follow-up,
     * so this answer must settle it.
     * - Text: taken as typed (trimmed, one pair of outer quotes removed); nothing else.
     * - Number, date, time, date-time, duration: the same readers and checks as [answer] (a past date, an hour without
     *   am/pm and a passed time ask again, once).
     * - Choice: an option, label or alias (0.7.2 strict: extra words or a modifier ask again with every option).
     * - Item: one existing item (0.7.2 extra-word rule); several ask again with those, none with every item. Never creates one.
     */
    fun field(action: ActionSpec, field: String, answer: String, known: Map<String, String>, today: LocalDate, locale: Locale = Locale.getDefault(),
              now: LocalTime? = null, options: List<String> = emptyList(), partial: String? = null, followUp: Boolean = false): FieldResult {
        val p = requireNotNull(action.param(field)) { "action '${action.name}' has no param '$field'" }
        val a = unquote(answer)
        if (a.isEmpty()) return FieldResult.Again("nothing was given", options, partial, followUp)
        if (p.type == ParamType.Text) return if (a.none { it.isLetterOrDigit() }) FieldResult.Again("nothing was given") else FieldResult.Ok(a)
        // a time: a bare hour ("8") is read too; without am/pm it asks once which half, as for a date-time
        if (p.type == ParamType.Time && options.isEmpty()) {
            val c = Ctx(a, today, locale, now)
            if (c.timeOdd == null) when (val r = (c.times.firstOrNull() ?: bareHour(c.s))?.let { c.time(it) }) {
                is Resolved.Ok -> return FieldResult.Ok(r.value.toString())
                is Resolved.Problem -> return FieldResult.Again(r.note, r.options, followUp = true)
                null -> {}
            }
        }
        // a date the reader rejects (a past date here, a 31 february): asked again with its reason
        if ((p.type == ParamType.Date || p.type == ParamType.DateTime) && options.isEmpty()) {
            val c = Ctx(a, today, locale, now)
            val r = c.dates.firstOrNull()?.let { Dates.resolve(it, today, p.direction) }
            if (r is Resolved.Problem) return FieldResult.Again(r.note, partial = partial)
        }
        // the action with only this field required and missing: answer() reads it like any one-param answer
        val one = ActionSpec(action.name, action.description, action.params.map { it.copy(required = it.name == field) }, action.screens,
            action.destructive, action.confirm, action.handler, action.inverse, action.timeoutMs)
        val ask = MapResult.Ask("", action.name, known - field, listOf(field), if (options.isEmpty()) emptyMap() else mapOf(field to options),
            listOfNotNull(partial).associateBy { field }, followUp)
        return when (val r = answer(ask, a, listOf(one), today, locale, now)) {
            is MapResult.Call -> r.values[field]?.let { FieldResult.Ok(it) } ?: FieldResult.Again(notRead(p))
            is MapResult.Ask -> FieldResult.Again(r.question.substringAfter("(", "").substringBeforeLast("). Try:", "").ifEmpty { notRead(p) },
                r.options[field].orEmpty(), r.partial[field], followUp = true)
            else -> when (val t = p.type) {
                is ParamType.Choice -> FieldResult.Again("'$a' is not one of the options", t.options)
                is ParamType.Item -> {
                    val all = t.list()
                    val hits = matchItems(all, a)
                    if (hits.size > 1) FieldResult.Again("'$a' matches more than one", hits) else FieldResult.Again("no match for '$a'", narrow(all, a, generic(p, action.name)))
                }
                else -> FieldResult.Again(notRead(p), options, partial, followUp)
            }
        }
    }

    private fun notRead(p: ParamSpec) = "not read as " + when (p.type) {
        ParamType.Number -> "a number"; ParamType.Date -> "a date"; ParamType.Time -> "a time"; ParamType.DateTime -> "a date and time"
        ParamType.Duration -> "a length of time"; else -> "a ${p.label}"
    }

    /** Trimmed, with one pair of outer quotes removed (a quoted "done" is the word, not the control). */
    internal fun unquote(v: String): String {
        val t = v.trim()
        val pairs = listOf('"' to '"', '\'' to '\'', '“' to '”', '‘' to '’')
        return pairs.firstOrNull { (o, c) -> t.length >= 2 && t.first() == o && t.last() == c }?.let { t.substring(1, t.length - 1).trim() } ?: t
    }

    /** [answer] when it gives a complete Call; null otherwise (also when it would ask again). */
    fun fill(ask: MapResult.Ask, answer: String, available: List<ActionSpec>, today: LocalDate, locale: Locale = Locale.getDefault(),
             now: LocalTime? = null): MapResult.Call? = answer(ask, answer, available, today, locale, now) as? MapResult.Call

    /**
     * One answer to an [ask] with an action: fills every missing param from [answer] alone (the model does not run).
     * Dates, times, date-times, durations and numbers by the parsers (the same checks as in a sentence; a reading from
     * [MapResult.Ask.options] can be picked by "morning" / "evening" or a month name), choices by their options, then the
     * rest of the answer is the one text value
     * (span by construction; a placeholder is no value). Returns the complete Call, or null when any param is still
     * missing, the action is no longer available, or the answer starts like a new command (its first word is the
     * verb of an available action, e.g. "delete the basil").
     *
     * Date-times merge with the part the sentence already gave ([MapResult.Ask.partial]): a time-only answer keeps the
     * date, a date-only answer keeps the time, an answer with both replaces both. A bare hour ("8") is read as a time.
     * One follow-up question is possible, only for a date-time: the answer's time without am/pm ("8 in the morning or
     * the evening?") or a time that has already passed today with [now] ("...: tomorrow?"); the known parts are kept.
     * A follow-up is never asked twice ([MapResult.Ask.followUp]): its answer must settle it, else null.
     * "yes" picks a question's single option. Returns a Call, that one follow-up Ask, or null.
     */
    fun answer(ask: MapResult.Ask, answer: String, available: List<ActionSpec>, today: LocalDate, locale: Locale = Locale.getDefault(),
               now: LocalTime? = null): MapResult? {
        val action = available.firstOrNull { it.name == ask.action } ?: return null
        val missing = ask.missing.map { action.param(it) ?: return null }
        if (startsCommand(answer, available)) return null
        val mask = StringBuilder(answer)
        fun take(r: IntRange) { for (i in r) if (i < mask.length) mask.setCharAt(i, ' ') }
        val got = LinkedHashMap<String, String>()
        /** A reading from the question's options picked by the answer's words, or null. */
        fun option(p: ParamSpec): String? {
            val opts = ask.options[p.name].orEmpty()
            if (opts.isEmpty()) return null
            if (p.type == ParamType.Date) {
                val months = Words.words(answer).mapNotNull { w -> Dates.spans("$w 1", today, locale).firstOrNull()?.takeIf { !it.bad }?.alts?.get(0)?.first?.monthValue }
                return opts.filter { LocalDate.parse(it).monthValue in months }.singleOrNull()
            }
            if (opts.size == 1 && Words.words(answer).any { it in YES }) return opts[0]
            return if (opts.size == 2) Times.half(answer.lowercase())?.let { opts[it] } else null
        }
        val follow = LinkedHashMap<String, Got.Miss>()
        for (p in missing.filter { it.type == ParamType.DateTime }) {
            val c = Ctx(mask.toString(), today, locale, now)
            if (c.dateOdd != null || c.timeOdd != null) return null
            val known = ask.partial[p.name]
            val kDate = known?.takeIf { '-' in it }?.let(LocalDate::parse)
            val kTime = known?.takeIf { ':' in it }?.let(LocalTime::parse)
            val dh = c.dates.firstOrNull()
            val th = c.times.firstOrNull() ?: bareHour(c.s)
            if (dh == null && th == null) { got[p.name] = option(p) ?: return null; continue }
            val date = when (val r = dh?.let { Dates.resolve(it, today, p.direction) }) {
                null -> kDate ?: today
                is Resolved.Ok -> r.value
                is Resolved.Problem -> return null
            }
            val again = ask.followUp // the one follow-up was already asked
            val time = when (val r = th?.let { c.time(it) }) {
                null -> kTime ?: return null // a date alone and no time known
                is Resolved.Ok -> r.value
                is Resolved.Problem -> {
                    if (again) return null
                    follow[p.name] = Got.Miss(r.note, r.options.map { "${date}T$it" }, partial = date.toString()); null
                }
            } ?: continue
            dh?.let { take(it.range) }; th?.let { take(it.range) }
            val past = passed(date, time, dateSaid = dh != null || kDate != null, p.direction, today, now)
            if (past == null) got[p.name] = "${date}T$time"
            else if (again) return null else follow[p.name] = past
        }
        for (p in missing.filter { it.type == ParamType.Date }) {
            val c = Ctx(mask.toString(), today, locale)
            if (c.dateOdd != null) return null
            val h = c.dates.firstOrNull()
            val r = h?.let { Dates.resolve(it, today, p.direction) }
            if (r is Resolved.Ok) { take(h.range); got[p.name] = r.value.toString() } else got[p.name] = option(p) ?: return null
        }
        for (p in missing.filter { it.type == ParamType.Time }) {
            val c = Ctx(mask.toString(), today, locale)
            if (c.timeOdd != null) return null
            val h = c.times.firstOrNull()
            val r = h?.let { c.time(it) }
            if (r is Resolved.Ok) { take(h.range); got[p.name] = r.value.toString() } else got[p.name] = option(p) ?: return null
        }
        for (p in missing.filter { it.type == ParamType.Duration }) {
            val c = Ctx(mask.toString(), today, locale)
            if (c.durOdd != null) return null
            val h = c.durations.firstOrNull()?.takeIf { it.seconds > 0 } ?: return null
            take(h.range); got[p.name] = h.seconds.toString()
        }
        for (p in missing.filter { it.type == ParamType.Number }) {
            val (r, n) = Words.numberSpan(mask.toString()) ?: return null
            take(r); got[p.name] = Words.fmt(n)
        }
        for (p in missing.filter { it.type is ParamType.Choice }) {
            val t = p.type as ParamType.Choice
            val o = choice(t, mask.toString(), CHOICE_EXTRA + (Words.words(p.name) + Words.words(p.label)).map(Words::stem)) ?: return null
            got[p.name] = o
            val ows = t.phrases(o).flatMap { Words.words(it) }.map(Words::stem)
            Regex("[\\p{L}\\p{N}']+").findAll(mask.toString()).filter { m -> ows.any { Words.close(Words.stem(m.value.lowercase()), it) } }.forEach { take(it.range) }
        }
        for (p in missing.filter { it.type is ParamType.Item }) {
            val hits = matchItems((p.type as ParamType.Item).list(), mask.toString())
            if (hits.size != 1) return null
            // 0.7.2: an answer with a word the item does not have ("old work") is no answer
            val okWords = FILLER + LEADING + kindStems(p) + setOf("one", "please")
            val hw = Words.words(hits[0])
            if (Words.words(mask.toString()).any { a -> a !in okWords && Words.stem(a) !in okWords &&
                    hw.none { w -> a == w || Words.stem(a) == Words.stem(w) || (w.length >= 5 && Words.close(a, w)) } }) return null
            got[p.name] = hits[0]
            val iws = Words.words(hits[0])
            Regex("[\\p{L}\\p{N}']+").findAll(mask.toString())
                .filter { m -> iws.any { w -> val a = m.value.lowercase(); a == w || Words.stem(a) == Words.stem(w) || (w.length >= 5 && Words.close(a, w)) } }
                .forEach { take(it.range) }
        }
        val texts = missing.filter { it.type == ParamType.Text }
        if (texts.size > 1) return null // one answer cannot be split between two free texts
        texts.firstOrNull()?.let { p ->
            // the words left after dates, numbers and choices, as typed, without leading "the", "a", "for", ...
            val toks = mask.toString().split(Regex("\\s+")).filter { it.isNotBlank() }.dropWhile { t -> Words.words(t).all { it in LEADING } }
            val v = clean(toks.joinToString(" ")).trim('!', '?').trim()
            if (v.isEmpty() || Words.isPlaceholder(v)) return null
            got[p.name] = v
        }
        val values = LinkedHashMap<String, String>()
        for (p in action.params) (got[p.name] ?: ask.values[p.name])?.let { values[p.name] = it }
        if (follow.isNotEmpty()) {
            val ps = follow.keys.map { action.param(it)!! }
            return MapResult.Ask(question(ps, follow.mapValues { it.value.note!! }), action.name, values, follow.keys.toList(),
                follow.mapValues { it.value.options }.filterValues { it.isNotEmpty() }, follow.mapNotNull { (k, v) -> v.partial?.let { k to it } }.toMap(),
                followUp = true)
        }
        if (action.params.any { it.required && it.name !in values }) return null
        return MapResult.Call(action.name, values)
    }

    private val YES = setOf("yes", "yeah", "yep", "sure", "ok", "okay", "right", "correct")

    /** An answer that is only an hour ("8", "eight", "at 8", "8 in the evening"): a time; the half of the day comes from its words. */
    private fun bareHour(s: String): TimeHit? {
        val m = Regex("^\\s*(?:at\\s+)?(${NumRe.HOUR})(?:\\s+(?:in the\\s+)?(?:morning|evening|afternoon|tonight|at night))?\\s*[.!]?\\s*$").find(s) ?: return null
        val g = m.groups[1]!!
        val h = g.value.toIntOrNull() ?: listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve").indexOf(g.value)
        if (h !in 0..23) return null
        return TimeHit(g.range, g.value, h, 0, h == 0 || h >= 13)
    }

    private val LEADING = setOf("the", "a", "an", "to", "for", "on", "at", "of", "my", "please", "is", "it's", "its")

    private fun startsCommand(answer: String, available: List<ActionSpec>): Boolean {
        val first = Words.words(answer).firstOrNull()?.let(Words::stem) ?: return false
        return available.any { a -> Words.stem(a.name.substringBefore('_').lowercase()) == first }
    }

    /** Sentence first: "january" from the model is fixed to the 3 january the user said. (Future dates, for the tests.) */
    internal fun date(sentence: String, modelValue: String, today: LocalDate, oneDateParam: Boolean = true, locale: Locale = Locale.UK): String? =
        (dateParam(DateDirection.Future, modelValue, Ctx(sentence, today, locale), oneDateParam, HashSet()) as? Got.Val)?.v

    private fun value(type: ParamType, raw: String, sentence: String): String? = when (type) {
        ParamType.Text -> clean(raw).takeIf { it.isNotEmpty() && !Words.isPlaceholder(it) && Words.spanKey(it) in Words.spanKey(sentence) }
        ParamType.Number -> Words.number(raw)?.let(Words::fmt)
        is ParamType.Choice -> choice(type, raw)
        ParamType.Date, ParamType.Time, ParamType.DateTime, ParamType.Duration -> error("parsed from the sentence in call()")
        is ParamType.Item -> error("items are handled in call()")
    }

    private fun clean(v: String) = v.trim().trim('"', '\'', '.', ',').trim()

    /**
     * The option [v] names: an option, label or alias equal to it, else the phrase whose words it contains (most words
     * wins). 0.7.2: every other word of [v] must be filler or one of [extraOk] (the param's own words): "every other week"
     * names no option (before: "every week").
     */
    private fun choice(t: ParamType.Choice, v: String, extraOk: Set<String> = CHOICE_EXTRA): String? {
        val o = looseChoice(t, v) ?: return null
        val pw = t.phrases(o).flatMap { Words.words(it) }.map(Words::stem)
        val extra = Words.words(v).filter { w -> val st = Words.stem(w); pw.none { Words.close(st, it) } && w !in extraOk && st !in extraOk }
        return if (extra.isEmpty()) o else null
    }

    private val CHOICE_EXTRA = setOf("the", "a", "an", "my", "our", "your", "to", "for", "on", "at", "of", "please", "is", "it's", "its", "it", "set", "make")

    private fun looseChoice(t: ParamType.Choice, v: String): String? {
        val s = v.lowercase().trim()
        val phrases = t.options.flatMap { o -> t.phrases(o).map { it to o } }
        phrases.filter { it.first == s }.map { it.second }.distinct().singleOrNull()?.let { return it }
        val ws = Words.words(s).map(Words::stem)
        val hits = phrases.filter { (ph, _) -> Words.words(ph).let { pw -> pw.isNotEmpty() && pw.map(Words::stem).all { ow -> ws.any { Words.close(it, ow) } } } }
        // "sans serif" also contains "serif": the phrase covering the most words wins; a tie between options is ambiguous -> Ask
        val best = hits.maxOfOrNull { Words.words(it.first).size } ?: return null
        return hits.filter { Words.words(it.first).size == best }.map { it.second }.distinct().singleOrNull()
    }
}

/** One guided answer read by [Validator.field]. */
sealed interface FieldResult {
    data class Ok(val value: String) : FieldResult
    /**
     * Not settled: ask the field again with [note] first. [options]: values to pick from (choice options, items, date-time
     * readings); [partial]: the part already known (a date-time's date); [followUp]: the next answer must settle it.
     */
    data class Again(val note: String, val options: List<String> = emptyList(), val partial: String? = null, val followUp: Boolean = false) : FieldResult
}
