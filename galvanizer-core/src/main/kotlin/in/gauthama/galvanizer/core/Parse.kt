package `in`.gauthama.galvanizer.core

import java.text.DateFormat
import java.text.SimpleDateFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/** Number words as regex alternatives (shared by the date, time and duration parsers). */
internal object NumRe {
    const val SMALL = "zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen"
    const val DIGIT = "one|two|three|four|five|six|seven|eight|nine"
    const val WORD = "(?:(?:twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)(?:[ -](?:$DIGIT))?|$SMALL)"
    const val HOUR = "(?:\\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"
}

/** The result of reading one value: usable, or a [Problem] whose note goes into the question. */
internal sealed interface Resolved<out T> {
    data class Ok<T>(val value: T) : Resolved<T>
    /** [options]: the readings one answer may pick from (e.g. the two orders of 10/12). */
    data class Problem(val note: String, val options: List<String> = emptyList()) : Resolved<Nothing>
}

/** [s] with the characters of [ranges] blanked, so the rest can be searched for words nothing has read. */
internal fun mask(s: String, ranges: List<IntRange>): String {
    val b = StringBuilder(s)
    for (r in ranges) for (i in r) if (i < b.length) b.setCharAt(i, ' ')
    return b.toString()
}

/**
 * A date said in a sentence. [alts]: its readings, each as (the next such day on or after today, the last one on or
 * before today): "friday" and "dec 3" float, "tomorrow" and "last friday" are fixed (the same date twice). Two
 * readings = a slashed date whose order is not clear ([askOrder]); none = a date-like span that cannot be read.
 */
internal class DateHit(val range: IntRange, val text: String, val alts: List<Pair<LocalDate, LocalDate>>, val askOrder: Boolean = false) {
    val bad: Boolean get() = alts.isEmpty()
}

/** All date maths lives here, in code. */
internal object Dates {
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val MONTH_NAMES = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
    private const val M = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\\b\\.?"
    private val DAYS = mapOf("mon" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY, "thu" to DayOfWeek.THURSDAY,
        "fri" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY, "sun" to DayOfWeek.SUNDAY)
    private const val TMRW = "(?:tomorrow|tomorow|tommorow|tommorrow|tmrw|tmr)"
    private val ORD = listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth", "eleventh", "twelfth",
        "thirteenth", "fourteenth", "fifteenth", "sixteenth", "seventeenth", "eighteenth", "nineteenth", "twentieth")
    private val ORDW = "(?:(?:twenty|thirty)[ -](?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth)|thirtieth|" + ORD.reversed().joinToString("|") + ")"
    private const val N = "(\\d+|an?|${NumRe.WORD})"

    private class R(val alts: List<Pair<LocalDate, LocalDate>>, val askOrder: Boolean = false)
    private fun fixed(d: LocalDate?) = R(if (d == null) emptyList() else listOf(d to d))

    private fun dayNum(s: String): Int? {
        s.toIntOrNull()?.let { return it }
        val w = s.replace('-', ' ')
        if (w == "thirtieth") return 30
        val p = w.split(' ')
        if (p.size == 2) return ORD.indexOf(p[1]).takeIf { it in 0..8 }?.let { (if (p[0] == "twenty") 20 else 30) + it + 1 }
        return ORD.indexOf(w).takeIf { it >= 0 }?.plus(1)
    }
    private fun count(s: String): Long? = if (s == "a" || s == "an") 1L else Words.number(s)?.takeIf { it >= 0 && it == Math.floor(it) }?.toLong()
    private fun shift(t: LocalDate, n: Long, unit: String) = when (unit[0]) { 'd' -> t.plusDays(n); 'w' -> t.plusWeeks(n); else -> t.plusMonths(n) }
    private fun month(s: String) = MONTHS.indexOf(s.take(3)) + 1
    private fun year(s: String) = s.toInt().let { if (s.length == 2) 2000 + it else it }

    /** Month [month], day [day]: in [year], or floating (next on/after today, last on/before today). */
    private fun md(t: LocalDate, month: Int, day: Int, year: Int?): List<Pair<LocalDate, LocalDate>> {
        fun at(y: Int) = runCatching { LocalDate.of(y, month, day) }.getOrNull()
        if (year != null) return listOfNotNull(at(year)?.let { it to it })
        val fwd = (0..8).firstNotNullOfOrNull { at(t.year + it)?.takeIf { d -> !d.isBefore(t) } } ?: return emptyList()
        val back = (0..8).firstNotNullOfOrNull { at(t.year - it)?.takeIf { d -> !d.isAfter(t) } } ?: return emptyList()
        return listOf(fwd to back)
    }

    /** "the 15th": the next 15th on or after today, the last one on or before today. */
    private fun dom(t: LocalDate, day: Int): R {
        val first = t.withDayOfMonth(1)
        fun at(m: LocalDate) = runCatching { m.withDayOfMonth(day) }.getOrNull()
        val fwd = (0L..12L).firstNotNullOfOrNull { at(first.plusMonths(it))?.takeIf { d -> !d.isBefore(t) } } ?: return R(emptyList())
        val back = (0L..12L).firstNotNullOfOrNull { at(first.minusMonths(it))?.takeIf { d -> !d.isAfter(t) } } ?: return R(emptyList())
        return R(listOf(fwd to back))
    }

    private fun weekday(t: LocalDate, d: DayOfWeek): Pair<LocalDate, LocalDate> {
        var f = t.plusDays(1); while (f.dayOfWeek != d) f = f.plusDays(1)
        var b = t.minusDays(1); while (b.dayOfWeek != d) b = b.minusDays(1)
        return f to b
    }

    /** Day first ("dd/MM") unless the locale's short date puts the month first (en-US: "M/d/yy"). */
    fun dayFirst(l: Locale): Boolean {
        val p = (DateFormat.getDateInstance(DateFormat.SHORT, l) as? SimpleDateFormat)?.toPattern() ?: return true
        val d = p.indexOf('d'); val m = p.indexOf('M')
        return d < 0 || m < 0 || d < m
    }

    /**
     * A slashed, dashed or dotted date: read in the locale's order. Both parts 12 or below and different -> both orders,
     * asked. Valid only in the other order -> that one, asked (never swapped silently). Neither -> unreadable.
     */
    private fun slashed(a: Int, b: Int, y: Int?, t: LocalDate, l: Locale): R {
        val (dl, ml) = if (dayFirst(l)) a to b else b to a
        val local = md(t, ml, dl, y); val other = md(t, dl, ml, y)
        return when {
            a == b || other.isEmpty() -> R(local)
            local.isEmpty() -> R(other, askOrder = true)
            else -> R(local + other, askOrder = true)
        }
    }

    private val rules: List<Pair<Regex, (MatchResult, LocalDate, Locale) -> R?>> = listOf(
        Regex("\\b(?:the )?day after $TMRW\\b") to { _, t, _ -> fixed(t.plusDays(2)) },
        Regex("\\b(?:the )?day before yesterday\\b") to { _, t, _ -> fixed(t.minusDays(2)) },
        Regex("\\b$TMRW\\b") to { _, t, _ -> fixed(t.plusDays(1)) },
        Regex("\\byesterday\\b") to { _, t, _ -> fixed(t.minusDays(1)) },
        Regex("\\b(?:today|tonight)\\b") to { _, t, _ -> fixed(t) },
        Regex("\\bnext week\\b") to { _, t, _ -> fixed(t.plusWeeks(1)) },
        Regex("\\bin $N (days?|weeks?|months?)\\b") to { m, t, _ -> count(m.groupValues[1])?.let { fixed(shift(t, it, m.groupValues[2])) } },
        Regex("\\b$N (days?|weeks?|months?) ago\\b") to { m, t, _ -> count(m.groupValues[1])?.let { fixed(shift(t, -it, m.groupValues[2])) } },
        Regex("\\b(\\d{4})[-/](\\d{1,2})[-/](\\d{1,2})\\b") to { m, _, _ ->
            fixed(runCatching { LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }.getOrNull())
        },
        Regex("\\b(\\d{1,2})\\.(\\d{1,2})\\.(\\d{4}|\\d{2})\\b") to { m, t, l -> slashed(m.groupValues[1].toInt(), m.groupValues[2].toInt(), year(m.groupValues[3]), t, l) },
        Regex("\\b(\\d{1,2})([/-])(\\d{1,2})(?:\\2(\\d{4}|\\d{2}))?\\b") to { m, t, l ->
            slashed(m.groupValues[1].toInt(), m.groupValues[3].toInt(), m.groupValues[4].takeIf { it.isNotEmpty() }?.let(::year), t, l)
        },
        Regex("\\b$M (\\d{1,2}|$ORDW)(?:st|nd|rd|th)?\\b(?:,? (\\d{4})\\b)?") to { m, t, _ ->
            dayNum(m.groupValues[2])?.let { R(md(t, month(m.groupValues[1]), it, m.groupValues[3].takeIf { y -> y.isNotEmpty() }?.toInt())) }
        },
        Regex("\\b(?:the )?(\\d{1,2}|$ORDW)(?:st|nd|rd|th)? (?:of )?$M(?:,? (\\d{4})\\b)?") to { m, t, _ ->
            dayNum(m.groupValues[1])?.let { R(md(t, month(m.groupValues[2]), it, m.groupValues[3].takeIf { y -> y.isNotEmpty() }?.toInt())) }
        },
        Regex("\\b(?:(last|next|this coming|this|coming|on) )?(mon|tue|wed|thu|fri|sat|sun)(?:day|s|sday|nesday|rsday|urday)?\\b") to { m, t, _ ->
            val (f, b) = weekday(t, DAYS.getValue(m.groupValues[2]))
            when (m.groupValues[1]) { "last" -> fixed(b); "next", "this", "coming", "this coming" -> fixed(f); else -> R(listOf(f to b)) }
        },
        Regex("\\bthe (\\d{1,2})(?:st|nd|rd|th)\\b") to { m, t, _ -> dom(t, m.groupValues[1].toInt()) },
        Regex("\\bon the ($ORDW)\\b") to { m, t, _ -> dayNum(m.groupValues[1])?.let { dom(t, it) } },
    )

    /** Every date-like span in [text] with its readings, non-overlapping, in order of position (unreadable ones too). */
    fun spans(text: String, today: LocalDate, locale: Locale = Locale.UK): List<DateHit> {
        val s = text.lowercase()
        val hits = ArrayList<DateHit>()
        for ((re, f) in rules) for (m in re.findAll(s)) {
            if (hits.any { it.range.first <= m.range.last && m.range.first <= it.range.last }) continue
            val r = f(m, today, locale) ?: continue
            hits += DateHit(m.range, m.value.trim(), r.alts, r.askOrder)
        }
        return hits.sortedBy { it.range.first }
    }

    /** Every distinct readable date in [text] (the forward reading), in order of position. */
    fun findAll(text: String, today: LocalDate): List<LocalDate> =
        spans(text, today).filter { !it.bad && !it.askOrder }.map { it.alts[0].first }.distinct()

    fun find(text: String, today: LocalDate): LocalDate? = findAll(text, today).firstOrNull()

    fun long(d: LocalDate) = "${d.dayOfMonth} ${MONTH_NAMES[d.monthValue - 1]} ${d.year}"

    /** One reading of [h] for [dir]; a past date under Future (a future one under Past) is a problem. */
    fun resolve(h: DateHit, t: LocalDate, dir: DateDirection): Resolved<LocalDate> {
        if (h.bad) return Resolved.Problem("could not read '${h.text}'")
        val ds = h.alts.map { (f, b) ->
            when (dir) {
                DateDirection.Future -> f
                DateDirection.Past -> b
                DateDirection.Nearest -> if (f == b || ChronoUnit.DAYS.between(t, f) <= ChronoUnit.DAYS.between(b, t)) f else b
            }
        }.distinct()
        if (h.askOrder) return Resolved.Problem("${h.text}: ${ds.joinToString(" or ") { long(it) }}?", ds.map { it.toString() })
        val d = ds.single()
        return when {
            dir == DateDirection.Future && d.isBefore(t) -> Resolved.Problem("a past date is not allowed here")
            dir == DateDirection.Past && d.isAfter(t) -> Resolved.Problem("a future date is not allowed here")
            else -> Resolved.Ok(d)
        }
    }

    private val ODD = Regex("\\b(?:weekend|fortnight|christmas|xmas|easter|thanksgiving|new year'?s?|diwali|holidays?|" +
        "(?:end|start|beginning|middle) of (?:the )?(?:day|week|month|year)|(?:this|next|last) (?:month|year)|last week|week after next|eod|eom)\\b" +
        "|\\b\\d{1,4}[/-]\\d{1,2}(?:[/-]\\d{1,4})?\\b|\\b\\d{1,2}\\.\\d{1,2}\\.\\d{2,4}\\b")

    /** A date-like word of [s] (lowercase) outside [read] that the parser cannot read, or null. */
    fun unreadable(s: String, read: List<IntRange>): String? = ODD.find(mask(s, read))?.value
}

internal object Words {
    private val UNITS = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

    fun words(s: String): List<String> = s.lowercase().replace("'", "").split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

    fun stem(w: String): String = when {
        w.length > 5 && w.endsWith("ing") -> w.dropLast(3)
        w.length > 4 && w.endsWith("ed") -> w.dropLast(2)
        w.length > 3 && w.endsWith("s") && !w.endsWith("ss") -> w.dropLast(1)
        else -> w
    }

    /** Equal, or one typo apart for words of 4+ letters. */
    fun close(a: String, b: String): Boolean = a == b || (min(a.length, b.length) >= 4 && abs(a.length - b.length) <= 1 && lev(a, b) <= 1)

    private fun lev(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    /** Digits ("1,000" with commas before groups of exactly three), or lowercase words. */
    // digits with thousands commas (1,000,000), the Indian grouping (1,00,000), plain digits, or a word
    private val TOKEN = Regex("-?\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?(?!\\d)|-?\\d{1,2}(?:,\\d{2})+,\\d{3}(?:\\.\\d+)?(?!\\d)|-?\\d+(?:\\.\\d+)?|[a-z]+")
    private val SCALES = setOf("hundred", "thousand", "lakh", "lakhs", "crore", "crores")

    /**
     * The number starting at token [i0], and the index after it: digits (+ "and a half"), or words: "twenty five",
     * "one hundred and five", "two thousand", "a dozen", "half a dozen", "two and a half", a bare "hundred", "one lakh fifty
     * thousand", "two crore". A lone "a" is no number.
     */
    private fun numberAt(t: List<MatchResult>, i0: Int): Pair<Double, Int>? {
        fun w(i: Int) = t.getOrNull(i)?.value
        fun andHalf(i: Int) = w(i) == "and" && w(i + 1) == "a" && w(i + 2) == "half"
        fun isDigits(x: String?) = x != null && x[0].isDigit()
        val first = t[i0].value
        var total = 0.0; var cur = 0.0
        var last = 0 // 0 nothing yet, 1 unit, 2 tens, 3 hundred, 4 thousand
        var i = i0
        if (first[0].isDigit() || first[0] == '-') {
            val v = first.replace(",", "").toDouble()
            // digits before a scale word go on as words: "1 lakh", "2.5 lakh", "2 thousand 400 and 40"
            if (w(i0 + 1) !in SCALES || v < 0) return if (andHalf(i0 + 1)) v + 0.5 to i0 + 4 else v to i0 + 1
            cur = v; last = 1; i++
        } else if (first == "half" && (w(i0 + 1) == "a" || w(i0 + 1) == "an") && w(i0 + 2) == "dozen") return 6.0 to i0 + 3
        else if (first == "a" || first == "an") {
            if (w(i0 + 1) !in setOf("hundred", "thousand", "lakh", "crore", "dozen")) return null
            cur = 1.0; last = 1; i++
        } else if (first in setOf("hundred", "thousand", "lakh", "crore")) {
            cur = 1.0; last = 1 // a bare "hundred" (speech writes "hundred rupees"): one of it
        }
        loop@ while (i < t.size) {
            val x = t[i].value
            val u = UNITS.indexOf(x); val tn = TENS.indexOf(x)
            when {
                u >= 0 && (last == 0 || last >= 3 || (last == 2 && u in 1..9)) -> { cur += u; last = 1 }
                tn >= 2 && (last == 0 || last >= 3) -> { cur += tn * 10; last = 2 }
                x == "hundred" && last in 1..2 -> { cur *= 100; last = 3 }
                x == "thousand" && last in 1..3 -> { total += cur * 1000; cur = 0.0; last = 4 }
                (x == "lakh" || x == "lakhs") && last in 1..3 -> { total += cur * 100_000; cur = 0.0; last = 4 }
                (x == "crore" || x == "crores") && last in 1..3 -> { total += cur * 10_000_000; cur = 0.0; last = 4 }
                x == "dozen" && last in 1..2 -> { cur *= 12; i++; break@loop }
                x == "and" && last != 0 && andHalf(i) -> { cur += 0.5; i += 3; break@loop }
                x == "and" && last >= 3 && (UNITS.indexOf(w(i + 1)) >= 0 || TENS.indexOf(w(i + 1)) >= 2 || isDigits(w(i + 1))) -> {}
                // digits after a scale word, below it: "two thousand 400", "four hundred and 40"
                isDigits(x) && ',' !in x && '.' !in x && last >= 3 && x.toDouble() < (if (last == 3) 100.0 else 1000.0) -> {
                    val d = x.toDouble(); cur += d; last = if (d >= 100) 3 else 2
                }
                else -> break@loop
            }
            i++
        }
        return if (last == 0) null else total + cur to i
    }

    /** First number in [s] with its character range (see [numberAt]). */
    fun numberSpan(s: String): Pair<IntRange, Double>? {
        val toks = TOKEN.findAll(s.lowercase()).toList()
        for (i in toks.indices) {
            val (v, end) = numberAt(toks, i) ?: continue
            return (toks[i].range.first..toks[end - 1].range.last) to v
        }
        return null
    }

    /** Every number in [s], in order, not overlapping, with its character range (see [numberAt]). */
    fun numberSpans(s: String): List<Pair<IntRange, Double>> {
        val toks = TOKEN.findAll(s.lowercase()).toList()
        val out = ArrayList<Pair<IntRange, Double>>()
        var i = 0
        while (i < toks.size) {
            val (v, end) = numberAt(toks, i) ?: run { i++; null } ?: continue
            out += (toks[i].range.first..toks[end - 1].range.last) to v
            i = end
        }
        return out
    }

    /** First number in [s]: digits or number words (see [numberAt]). */
    fun number(s: String): Double? = numberSpan(s)?.second

    /** Words that name nothing: a text value made only of these is no value. */
    val PLACEHOLDERS = setOf("something", "it", "this", "that", "stuff", "thing", "things", "anything", "some", "the", "a", "an", "one")
    fun isPlaceholder(v: String): Boolean = words(v).let { it.isEmpty() || it.all { w -> w in PLACEHOLDERS } }

    fun fmt(d: Double): String = if (d == Math.floor(d) && !d.isInfinite()) d.toLong().toString() else d.toString()

    /** Lowercase letters and digits with single spaces, padded, for whole-word containment checks. */
    fun spanKey(s: String): String = " " + s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim() + " "
}
