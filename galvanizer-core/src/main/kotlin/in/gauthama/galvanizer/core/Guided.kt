package `in`.gauthama.galvanizer.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Unreadable answers for one field before the session gives up on it (optional: default kept; required: cancelled). */
const val GUIDED_MAX_REASKS = 2

/**
 * Everything a guided session holds, in plain types (galvanizer-android keeps it across rotation).
 * [current]: the field being asked, or null for the summary. [history]: fields asked, in order (for Back).
 * [options], [partial], [followUp]: the pending readings of [current] ([FieldResult.Again]). [note]: said before the question.
 */
data class GuidedState(
    val action: String,
    val values: Map<String, String>,
    val current: String?,
    val history: List<String> = emptyList(),
    val retries: Int = 0,
    val options: List<String> = emptyList(),
    val partial: String? = null,
    val followUp: Boolean = false,
    val note: String? = null,
    val editing: Boolean = false,
    /** Optional fields the first sentence named but did not settle (an unmatched category): asked once, like required ones. */
    val extra: List<String> = emptyList(),
)

/** A button: [value] is what is stored when it is tapped, [label] what it shows. */
data class GuidedOption(val value: String, val label: String)

/** A summary line: the field, its label, what is shown, and whether a value (not the default or none) is set. */
data class SummaryLine(val field: String, val label: String, val value: String, val set: Boolean)

/** What the bar shows for a session. */
sealed interface GuidedStep {
    /**
     * Ask for [field]. [text]: "Area (3 of 6)" or "Date (2 of 6). For example: tomorrow", with [note] before it when the
     * last answer was not read. [number] of [total] is the progress (0 when a value is being changed from the summary).
     */
    data class Question(
        val field: ParamSpec, val text: String, val note: String?, val number: Int, val total: Int, val options: List<GuidedOption>,
        val canBack: Boolean, val canSkip: Boolean, val canDone: Boolean,
    ) : GuidedStep
    data class Summary(val title: String, val lines: List<SummaryLine>, val note: String? = null) : GuidedStep
    data class Finished(val call: MapResult.Call) : GuidedStep
    data class Cancelled(val reason: String) : GuidedStep
}

/**
 * Guided mode (0.8.0) for an action declared with [ActionBuilder.guided]: pure state, no clock and no Android. The first
 * sentence went through the guard, the mapper and the validator as usual; [start] keeps every value it found and asks
 * the missing required values one at a time, in declaration order (plus a value a given dependent [ActionSpec.requires]),
 * reading each answer with [Validator.field] (no model). Optional values are not asked: the summary lists them with their
 * default and [change] edits one. [confirm] on the summary gives the Call (the same Call the single action would give for
 * the same values). Typed control words count only as the whole answer: back, skip, done, cancel, confirm, change <field>;
 * in quotes they are plain text.
 *
 * Stage 2 hook: [order] (the asking order) and [optionsFor] (a field's options given the answers so far) are the two
 * places dependencies will change; today they are declaration order and the field's own options.
 */
class GuidedSession private constructor(
    val action: ActionSpec, state: GuidedState,
    private val today: () -> LocalDate, private val now: () -> LocalTime?, private val locale: Locale,
) {
    var state: GuidedState = state
        private set
    var step: GuidedStep = GuidedStep.Summary("", emptyList())
        private set

    init { step = render() }

    companion object {
        /**
         * A session from the validated first result for a guided [action]: a Call (nothing missing: the summary at once) or
         * an Ask with that action (its values are kept; its options and partial reading go to its first missing field).
         */
        fun start(action: ActionSpec, first: MapResult, today: () -> LocalDate = { LocalDate.now() }, now: () -> LocalTime? = { LocalTime.now() },
                  locale: Locale = Locale.getDefault()): GuidedSession {
            val st = when (first) {
                is MapResult.Call -> { require(first.action == action.name); GuidedState(action.name, first.values, null) }
                is MapResult.Ask -> {
                    require(first.action == action.name) { "an Ask without the action cannot start a session" }
                    GuidedState(action.name, first.values, null, extra = first.missing.filter { action.param(it)?.required == false })
                }
                else -> throw IllegalArgumentException("a session starts from a Call or an Ask, not $first")
            }
            val s = GuidedSession(action, st, today, now, locale)
            val f = s.queue().firstOrNull()
            if (f != null && first is MapResult.Ask) {
                s.go(f, options = first.options[f].orEmpty(), partial = first.partial[f], followUp = first.followUp, note = noteFor(first, action.param(f)!!))
            } else s.advance(null)
            return s
        }

        /** A session from a saved [state] (rotation); null when the action is gone or the state does not fit it. */
        fun restore(action: ActionSpec, state: GuidedState, today: () -> LocalDate = { LocalDate.now() }, now: () -> LocalTime? = { LocalTime.now() },
                    locale: Locale = Locale.getDefault()): GuidedSession? {
            val names = action.params.map { it.name }.toSet()
            if (state.action != action.name || !names.containsAll(state.values.keys + state.history + state.extra + listOfNotNull(state.current))) return null
            return GuidedSession(action, state, today, now, locale)
        }

        /** The first sentence's note for [p] ("'fortnightly' is not one of them", "needed for the repeat"), without its options list. */
        private fun noteFor(ask: MapResult.Ask, p: ParamSpec): String? {
            val start = ask.question.indexOf(p.label + " (").takeIf { it >= 0 } ?: return null
            val inner = ask.question.substring(start + p.label.length + 2).substringBefore(")")
            return inner.split("; ").filterNot { it.startsWith("options:") }.joinToString("; ").ifEmpty { null }
        }

        val CONTROLS = setOf("back", "skip", "done", "cancel", "confirm")
        /** A whole answer that says "nothing": an optional field keeps its default, a required one is asked again. */
        val REFUSALS = setOf("no", "nope", "none", "nothing", "no thanks", "no thank you", "not that one", "neither", "not now", "nah")
    }

    // ---- what is missing, in which order ----

    /** What is still to be asked, in asking order: [missing] plus the first sentence's unsettled optional fields. */
    fun queue(): List<String> = order((missing() + state.extra.filter { it !in state.values }).distinct())

    /** Required values not set, plus a value needed by a dependent value the user set (not its default); asking order. */
    fun missing(): List<String> {
        val v = state.values
        val need = action.params.filter { it.required && it.name !in v }.map { it.name }.toMutableList()
        for ((d, n) in action.requires) {
            val dp = action.param(d) ?: continue
            if (d in v && v[d] != Validator.defaultValue(dp, today()) && n !in v && n !in need) need += n
        }
        return order(need)
    }

    /** Stage 1: declaration order. Stage 2 replaces this with a topological order over requires (hook). */
    internal fun order(fields: List<String>): List<String> = fields.sortedBy { f -> action.params.indexOfFirst { it.name == f } }

    /** The buttons for [p]: pending readings first, else choice options or the current items. Stage 2: depends on [values] (hook). */
    internal fun optionsFor(p: ParamSpec, @Suppress("UNUSED_PARAMETER") values: Map<String, String>): List<GuidedOption> {
        if (state.options.isNotEmpty()) return state.options.map { GuidedOption(it, show(p, it)) }
        return when (val t = p.type) {
            is ParamType.Choice -> t.options.map { GuidedOption(it, t.label(it)) }
            is ParamType.Item -> t.list().map { GuidedOption(it, it) }
            else -> emptyList()
        }
    }

    // ---- input ----

    /** A typed or spoken answer (already reviewed by the user). Control words count only as the whole answer. */
    fun answer(text: String): GuidedStep {
        val raw = text.trim()
        val quoted = Validator.unquote(raw) != raw
        val word = raw.lowercase().trimEnd('.', '!', '?').trim()
        if (!quoted) {
            when (word) {
                "back" -> return back(); "skip" -> return skip(); "done" -> return done(); "cancel" -> return cancel(); "confirm" -> if (state.current == null) return confirm()
            }
            if (word.startsWith("change ")) return change(word.removePrefix("change ").trim())
        }
        val f = state.current ?: return set(state.copy(note = "Tap a line to change it, or Confirm."))
        val p = action.param(f)!!
        optionMatch(raw)?.let { return take(p, it.value) }
        if (!quoted && word in REFUSALS) {
            return if (!p.required) { restoreDefault(p); advance(f) } else again(p, "the ${p.label} is needed")
        }
        return when (val r = Validator.field(action, f, raw, state.values, today(), locale, now(), state.options, state.partial, state.followUp)) {
            is FieldResult.Ok -> take(p, r.value)
            is FieldResult.Again -> again(p, r.note, r.options, r.partial, r.followUp)
        }
    }

    /** True when [text] names an option of the pending question (value, label or alias): the bar skips the guard for it. */
    fun isOption(text: String): Boolean = optionMatch(text) != null

    private fun optionMatch(text: String): GuidedOption? {
        val f = state.current ?: return null
        val p = action.param(f)!!
        val t = Validator.unquote(text).lowercase().trimEnd('.', '!', '?').trim()
        if (t.isEmpty()) return null
        val opts = optionsFor(p, state.values)
        opts.firstOrNull { it.value.lowercase() == t || it.label.lowercase() == t }?.let { return it }
        val c = p.type as? ParamType.Choice ?: return null
        return opts.firstOrNull { o -> t in c.phrases(o.value) }
    }

    /** A tapped option ([GuidedOption.value] of the current question). */
    fun pick(value: String): GuidedStep {
        val f = state.current ?: return step
        val p = action.param(f)!!
        val o = optionsFor(p, state.values).firstOrNull { it.value == value } ?: return step
        return take(p, o.value)
    }

    fun back(): GuidedStep {
        val cur = state.current
        val i = if (cur == null) state.history.size else state.history.indexOf(cur).let { if (it < 0) state.history.size else it }
        val prev = state.history.getOrNull(i - 1)
            ?: return set(state.copy(note = if (cur == null) "Nothing was asked; tap a line to change it." else "This is the first question."))
        return go(prev, editing = true)
    }

    fun skip(): GuidedStep {
        val f = state.current ?: return step
        val p = action.param(f)!!
        if (p.required) return set(state.copy(note = "The ${p.label} is needed; it cannot be skipped."))
        restoreDefault(p)
        return advance(f)
    }

    fun done(): GuidedStep {
        val m = missing()
        if (m.isNotEmpty()) return set(state.copy(note = "Still needed: " + m.joinToString(", ") { action.param(it)!!.label } + "."))
        return toSummary()
    }

    /** Change a field by name or label (a summary line, or "change <field>"). */
    fun change(field: String): GuidedStep {
        val k = field.trim().lowercase()
        val p = action.params.firstOrNull { it.name.lowercase() == k || it.label.lowercase() == k || it.name.replace('_', ' ') == k }
            ?: return set(state.copy(note = "There is no ${field.trim()} here."))
        return go(p.name, editing = true)
    }

    fun cancel(): GuidedStep { step = GuidedStep.Cancelled("Cancelled"); return step }

    /** On the summary with nothing missing: the Call, with the values in declaration order. */
    fun confirm(): GuidedStep {
        if (state.current != null) return step
        val m = missing()
        if (m.isNotEmpty()) return go(m.first(), note = "The ${action.param(m.first())!!.label} is needed.")
        val v = LinkedHashMap<String, String>()
        for (p in action.params) state.values[p.name]?.let { v[p.name] = it }
        step = GuidedStep.Finished(MapResult.Call(action.name, v))
        return step
    }

    // ---- transitions ----

    private fun take(p: ParamSpec, value: String): GuidedStep {
        state = state.copy(values = state.values + (p.name to value), extra = state.extra - p.name)
        return advance(p.name)
    }

    private fun again(p: ParamSpec, note: String, options: List<String> = emptyList(), partial: String? = null, followUp: Boolean = false): GuidedStep {
        val n = state.retries + 1
        if (n > GUIDED_MAX_REASKS) {
            if (p.required) { step = GuidedStep.Cancelled("Could not read the ${p.label}; cancelled."); return step }
            restoreDefault(p)
            return advance(p.name, note = "Could not read the ${p.label}; kept ${display(p)}.")
        }
        val keepOpts = options.ifEmpty { if (p.type is ParamType.Choice || p.type is ParamType.Item) emptyList() else state.options }
        state = state.copy(retries = n, note = note.replaceFirstChar { it.uppercase() }.let { if (it.last() in ".?!") it else "$it." }, options = keepOpts, partial = partial ?: state.partial,
            followUp = followUp)
        return set(state)
    }

    private fun restoreDefault(p: ParamSpec) {
        val d = Validator.defaultValue(p, today())
        state = state.copy(values = if (d != null) state.values + (p.name to d) else state.values - p.name, extra = state.extra - p.name)
    }

    /** After [from] was answered (or skipped): the next missing field, else the summary. */
    private fun advance(from: String?, note: String? = null): GuidedStep {
        val next = queue().firstOrNull()
        return if (next != null) go(next, note = note) else toSummary(note)
    }

    private fun go(f: String, options: List<String> = emptyList(), partial: String? = null, followUp: Boolean = false, note: String? = null,
                   editing: Boolean = false): GuidedStep {
        // a value changed from the summary (or revisited by Back) does not join the Back history
        val h = if (f in state.history || editing) state.history else state.history + f
        state = state.copy(current = f, history = h, retries = 0, options = options, partial = partial, followUp = followUp, note = note, editing = editing)
        return set(state)
    }

    private fun toSummary(note: String? = null): GuidedStep =
        set(state.copy(current = null, retries = 0, options = emptyList(), partial = null, followUp = false, note = note, editing = false))

    private fun set(s: GuidedState): GuidedStep { state = s; step = render(); return step }

    // ---- what the bar shows ----

    private fun render(): GuidedStep {
        val f = state.current ?: return GuidedStep.Summary(action.description, action.params.map { line(it) }, state.note)
        val p = action.param(f)!!
        val opts = optionsFor(p, state.values)
        val m = missing()
        val order = (state.history + queue()).distinct()
        val number = if (state.editing) 0 else order.indexOf(f) + 1
        val label = p.label.replaceFirstChar { it.uppercase() }
        val head = when {
            number == 0 -> "$label, now ${display(p)}"
            else -> "$label ($number of ${order.size})"
        }
        // no "For example" with options (the buttons show them) or with only the label placeholder ("<note>")
        val text = head + if (opts.isEmpty() && !p.example.startsWith("<")) ". For example: ${p.example}" else ""
        val i = state.history.indexOf(f)
        return GuidedStep.Question(p, text, state.note, number, order.size, opts,
            canBack = i > 0, canSkip = !p.required, canDone = m.isEmpty())
    }

    private fun line(p: ParamSpec): SummaryLine {
        val v = state.values[p.name]
        return SummaryLine(p.name, p.label.replaceFirstChar { it.uppercase() }, display(p), v != null && v != Validator.defaultValue(p, today()))
    }

    /** The current value of [p] as shown, or its none label (read now with the values said so, then fixed) / "Not set". */
    fun display(p: ParamSpec): String = state.values[p.name]?.let { show(p, it) }
        ?: p.noneLabelOf?.let { f -> runCatching { f(state.values.toMap()) }.getOrNull()?.trim()?.ifEmpty { null } } ?: p.noneLabel ?: "Not set"

    /** [v] (a stored value of [p]) as a person reads it: "Wed 9 Dec", "8:00 pm", "Every week", "1 h 30 min". */
    fun show(p: ParamSpec, v: String): String = runCatching {
        val day = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
        val dayYear = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)
        fun d(x: LocalDate) = x.format(if (x.year == today().year) day else dayYear)
        fun t(x: LocalTime) = x.format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)).lowercase()
        when (val ty = p.type) {
            ParamType.Date -> d(LocalDate.parse(v))
            ParamType.Time -> t(LocalTime.parse(v))
            ParamType.DateTime -> LocalDateTime.parse(v).let { "${d(it.toLocalDate())}, ${t(it.toLocalTime())}" }
            ParamType.Duration -> v.toLong().let { s ->
                listOfNotNull((s / 3600).takeIf { it > 0 }?.let { "$it h" }, (s % 3600 / 60).takeIf { it > 0 }?.let { "$it min" },
                    (s % 60).takeIf { it > 0 }?.let { "$it s" }).joinToString(" ").ifEmpty { "0 min" }
            }
            is ParamType.Choice -> ty.label(v)
            else -> v
        }
    }.getOrDefault(v)
}
