package `in`.gauthama.galvanizer.core

import java.time.LocalTime
import kotlin.math.roundToLong

/** A time of day said in a sentence: [h] 0..23 when [fixed] (am/pm, 24-hour, noon), else 1..12 and the half of the day open. */
internal class TimeHit(val range: IntRange, val text: String, val h: Int, val m: Int, val fixed: Boolean)

/** Times of day: 19:00, 07:30, 7 pm, 7:30 pm, seven thirty pm, half past seven, quarter to six, 7 o'clock, at 7, noon, midnight. */
internal object Times {
    private const val H = NumRe.HOUR
    private const val AP = "(?:\\s*(a\\.m\\.?|p\\.m\\.?|am|pm)(?![a-z]))"
    private const val MW = "(?:oh (?:${NumRe.DIGIT})|\\d{2}|(?:twenty|thirty|forty|fifty)(?:[ -](?:${NumRe.DIGIT}))?|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen)"
    private const val NOT_A_TIME = "(?!\\s*(?:[:.%/]\\d|%|percent|days?\\b|weeks?\\b|months?\\b|years?\\b|hours?\\b|hrs?\\b|minutes?\\b|mins?\\b|seconds?\\b|secs?\\b|people\\b|times\\b|o'?clock|a\\.?m\\b|p\\.?m\\b))"
    private val HOURS = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")

    private fun hour(s: String) = s.toIntOrNull() ?: HOURS.indexOf(s)
    private fun minutes(s: String): Int? = when {
        s.isEmpty() -> 0
        s == "half" -> 30
        s == "quarter" -> 15
        s.startsWith("oh ") -> HOURS.indexOf(s.removePrefix("oh "))
        else -> Words.number(s)?.toInt()
    }

    private fun mk(r: IntRange, text: String, h: Int, m: Int?, ap: String, fixed24: Boolean = false): TimeHit? {
        if (m == null || m !in 0..59) return null
        if (ap.isNotEmpty()) {
            if (h !in 1..12) return null
            return TimeHit(r, text, h % 12 + (if (ap.startsWith("p")) 12 else 0), m, true)
        }
        if (h !in 0..23) return null
        return TimeHit(r, text, h, m, fixed24 || h == 0 || h >= 13)
    }

    private val rules: List<Pair<Regex, (MatchResult) -> TimeHit?>> = listOf(
        Regex("\\b(?:12 ?)?(noon|midday|midnight)\\b") to { m -> TimeHit(m.range, m.value, if (m.groupValues[1] == "midnight") 0 else 12, 0, true) },
        Regex("\\b(half|quarter|\\d{1,2}|${NumRe.WORD})(?: minutes?)? (past|to) ($H)\\b$AP?") to { m ->
            val min = minutes(m.groupValues[1]); val h = hour(m.groupValues[3])
            if (m.groupValues[2] == "past") mk(m.range, m.value, h, min, m.groupValues[4])
            else min?.let { mk(m.range, m.value, if (h == 1) 12 else h - 1, 60 - it, m.groupValues[4]) }
        },
        Regex("\\b(\\d{1,2}):(\\d{2})\\b$AP?") to { m ->
            val g = m.groupValues[1]
            mk(m.range, m.value, g.toInt(), m.groupValues[2].toInt(), m.groupValues[3], fixed24 = g.length == 2 && g[0] == '0')
        },
        Regex("\\b(\\d{1,2})\\.(\\d{2})$AP") to { m -> mk(m.range, m.value, m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3]) },
        Regex("\\b($H)(?: ($MW))?$AP") to { m -> mk(m.range, m.value, hour(m.groupValues[1]), minutes(m.groupValues[2]), m.groupValues[3]) },
        Regex("\\b($H) o'?clock\\b$AP?") to { m -> mk(m.range, m.value, hour(m.groupValues[1]), 0, m.groupValues[2]) },
        Regex("\\b(?:at|by|around|till|until|from|before|after) ($H)(?: ($MW))?\\b$NOT_A_TIME") to { m ->
            val text = m.groupValues[1] + (m.groupValues[2].takeIf { it.isNotEmpty() }?.let { " $it" } ?: "")
            mk(m.range, text, hour(m.groupValues[1]), minutes(m.groupValues[2]), "")
        },
    )

    /** Every time of day in [text], non-overlapping, in order of position. */
    fun spans(text: String): List<TimeHit> {
        val s = text.lowercase().replace('’', '\'')
        val hits = ArrayList<TimeHit>()
        for ((re, f) in rules) for (m in re.findAll(s)) {
            if (hits.any { it.range.first <= m.range.last && m.range.first <= it.range.last }) continue
            hits += f(m) ?: continue
        }
        return hits.sortedBy { it.range.first }
    }

    private val AMW = Regex("\\b(?:morning|breakfast)\\b")
    private val PMW = Regex("\\b(?:evening|afternoon|tonight|night|dinner)\\b")

    /** "morning" -> 0, "evening" -> 1, both or neither -> null. */
    fun half(s: String): Int? {
        val a = AMW.containsMatchIn(s) || Regex("\\b(?:a\\.m\\.?|am)(?![a-z])").containsMatchIn(s)
        val p = PMW.containsMatchIn(s) || Regex("\\b(?:p\\.m\\.?|pm)(?![a-z])").containsMatchIn(s)
        return if (a == p) null else if (a) 0 else 1
    }

    /**
     * The time of [h]. A 12-hour time without am/pm takes the half of the day from the words after it ("at 7 tomorrow
     * morning"), else from the sentence ("tonight at 7"): morning / breakfast, or evening / afternoon / tonight / night /
     * dinner. Neither or both -> a problem asking which (options: the morning time, the evening time).
     */
    fun resolve(h: TimeHit, s: String): Resolved<LocalTime> {
        if (h.fixed) return Resolved.Ok(LocalTime.of(h.h, h.m))
        val am = LocalTime.of(h.h % 12, h.m); val pm = LocalTime.of(h.h % 12 + 12, h.m)
        val after = s.substring(minOf(s.length, h.range.last + 1), minOf(s.length, h.range.last + 26))
        for (ctx in listOf(after, s)) {
            val a = AMW.containsMatchIn(ctx); val p = PMW.containsMatchIn(ctx)
            if (a != p) return Resolved.Ok(if (a) am else pm)
        }
        return Resolved.Problem("${h.text} in the morning or the evening?", listOf(am.toString(), pm.toString()))
    }

    private val RELATIVE = Regex("\\bin (?:\\d+(?:\\.\\d+)?|an?|half an?|a few|a couple of|${NumRe.WORD})(?: and a half)? ?(?:hours?|hrs?|minutes?|mins?|seconds?|secs?)\\b")
    /** "in an hour", "in 30 minutes": a time relative to now, which needs a clock the validator does not have. */
    fun relative(s: String): String? = RELATIVE.find(s)?.value

    private val ODD = Regex("\\b\\d{1,2}:\\d{2}\\b|o'?clock|\\b\\d{1,2}\\s*(?:a\\.m\\.|p\\.m\\.|am|pm)(?![a-z])|\\bhalf past\\b|\\bquarter (?:past|to)\\b|\\b(?:noon|midnight|midday)\\b")
    /** A time-like word of [s] outside [read] that the parser cannot read, or null. */
    fun unreadable(s: String, read: List<IntRange>): String? = ODD.find(mask(s, read))?.value?.trim()
}

/** A duration said in a sentence, in whole seconds. */
internal class DurHit(val range: IntRange, val text: String, val seconds: Long)

/** Durations: 30 minutes, 30 min, an hour, half an hour, an hour and a half, 1.5 hours, two and a half hours, 1h30, 90 seconds, 2 hours 15 minutes. */
internal object Durations {
    private const val UNIT = "seconds?|secs?|minutes?|mins?|hours?|hrs?|days?|weeks?"
    private fun unit(u: String): Long = when (u[0]) { 's' -> 1L; 'm' -> 60L; 'h' -> 3600L; 'd' -> 86_400L; else -> 604_800L }
    private fun amount(n: String): Double? = when {
        n.startsWith("half") -> 0.5
        n.contains("quarter") -> 0.25
        n == "a couple of" -> 2.0
        n == "a" || n == "an" -> 1.0
        else -> Words.number(n)
    }

    private val rules: List<Pair<Regex, (MatchResult) -> Long?>> = listOf(
        Regex("\\b(\\d+)h(?: ?(\\d{1,2})(?:m|min|mins)?)?\\b") to { m -> m.groupValues[1].toLong() * 3600 + (m.groupValues[2].toLongOrNull() ?: 0) * 60 },
        Regex("\\b(\\d+)(m|s)\\b") to { m -> m.groupValues[1].toLong() * unit(m.groupValues[2]) },
        Regex("\\b(\\d+(?:\\.\\d+)?(?: and a half)?|${NumRe.WORD}(?: and a half)?|half(?: an?)?|a quarter of an?|quarter of an?|a couple of|an?) ?($UNIT)\\b( and a half\\b)?") to { m ->
            amount(m.groupValues[1])?.let { n -> ((n + if (m.groupValues[3].isNotEmpty()) 0.5 else 0.0) * unit(m.groupValues[2])).roundToLong() }
        },
    )

    /** Every duration in [text], in order; parts next to each other ("2 hours 15 minutes", "an hour and 30 minutes") added up. */
    fun spans(text: String): List<DurHit> {
        val s = text.lowercase()
        val hits = ArrayList<DurHit>()
        for ((re, f) in rules) for (m in re.findAll(s)) {
            if (hits.any { it.range.first <= m.range.last && m.range.first <= it.range.last }) continue
            val sec = f(m) ?: continue
            hits += DurHit(m.range, m.value.trim(), sec)
        }
        val out = ArrayList<DurHit>()
        for (h in hits.sortedBy { it.range.first }) {
            val p = out.lastOrNull()
            if (p != null && Regex("\\s*,?\\s*(?:and\\s+)?").matches(s.substring(p.range.last + 1, h.range.first))) {
                out[out.size - 1] = DurHit(p.range.first..h.range.last, s.substring(p.range.first, h.range.last + 1), p.seconds + h.seconds)
            } else out += h
        }
        return out
    }

    private val ODD = Regex("\\b(?:hours?|hrs?|minutes?|mins?|seconds?|secs?)\\b|\\b\\d+:\\d{2}\\b")
    /** A duration-like word of [s] outside [read] that the parser cannot read, or null. */
    fun unreadable(s: String, read: List<IntRange>): String? = ODD.find(mask(s, read))?.value

    /** "1 h 30 min", "90 s" -> "1 min 30 s". */
    fun show(seconds: Long): String = listOfNotNull(
        (seconds / 3600).takeIf { it > 0 }?.let { "$it h" },
        (seconds % 3600 / 60).takeIf { it > 0 }?.let { "$it min" },
        (seconds % 60).takeIf { it > 0 }?.let { "$it s" },
    ).joinToString(" ").ifEmpty { "0 s" }
}
