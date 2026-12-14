package `in`.gauthama.galvanizer.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

/** Validated values handed to a handler, typed by the action's params. */
class Values internal constructor(private val action: ActionSpec, private val raw: Map<String, String>) {
    val asMap: Map<String, String> get() = raw
    fun has(name: String): Boolean = name in raw
    fun text(name: String): String = get(name, ParamType.Text::class.java)
    fun number(name: String): Double = get(name, ParamType.Number::class.java).toDouble()
    fun date(name: String): LocalDate = LocalDate.parse(get(name, ParamType.Date::class.java))
    fun time(name: String): LocalTime = LocalTime.parse(get(name, ParamType.Time::class.java))
    fun dateTime(name: String): LocalDateTime = LocalDateTime.parse(get(name, ParamType.DateTime::class.java))
    fun duration(name: String): java.time.Duration = java.time.Duration.ofSeconds(get(name, ParamType.Duration::class.java).toLong())
    fun choice(name: String): String = get(name, ParamType.Choice::class.java)
    /** The canonical name of the matched existing item. */
    fun item(name: String): String = get(name, ParamType.Item::class.java)

    /** 0.9.0: a required value, or an optional one with a default (filled in when the user gave none). */
    operator fun <T> get(p: Req<T>): T = value(p) ?: action.param(p.name)?.let { Validator.defaultValue(it, LocalDate.now()) }?.let(p.read)
        ?: throw IllegalStateException("param '${p.name}' of '${action.name}' has no value")
    /** 0.9.0: an optional value, or null. */
    operator fun <T> get(p: Opt<T>): T? = value(p)
    /** 0.9.0: a handle from the older forms (`required = ...`): null when the value was not given. */
    operator fun <T> get(p: Param<T>): T? = value(p)

    private fun <T> value(p: Param<T>): T? {
        require(p.action == action.name) { "the handle of '${p.name}' belongs to action '${p.action}', not '${action.name}'" }
        p.replaced?.let { throw IllegalStateException(it) }
        return raw[p.name]?.let(p.read)
    }

    private fun get(name: String, type: Class<*>): String {
        val p = requireNotNull(action.param(name)) { "'${action.name}' has no param '$name'" }
        require(type.isInstance(p.type)) { "param '$name' of '${action.name}' is ${p.type}, not ${type.simpleName}" }
        return requireNotNull(raw[name]) { "param '$name' was not given (optional?); check has(\"$name\") first" }
    }
}

sealed interface ExecResult {
    /** The handler reported success. [undo] is non-null only when the action declares an inverse. */
    class Done(val undo: Undo?) : ExecResult
    /** Destructive action: show the preview and call again with confirmed = true. */
    object NeedsConfirm : ExecResult
    data class Blocked(val reason: String) : ExecResult
    data class Failed(val error: Throwable) : ExecResult
}

/** The inverse of one finished call. */
class Undo internal constructor(private val work: Work, private val values: Values, val timeoutMs: Long, private val result: Any? = null) {
    val isAsync: Boolean get() = work.async
    /** Starts the inverse on the calling thread; [onEnd] gets Done (without undo) or Failed once, maybe from another thread. */
    fun start(onEnd: (ExecResult) -> Unit) = runWork(work, values, result) { e, _ -> onEnd(e?.let { ExecResult.Failed(it) } ?: ExecResult.Done(null)) }
    /** A synchronous inverse only: runs it and rethrows its error. */
    operator fun invoke() {
        check(!work.async) { "async inverse: use start(onEnd)" }
        var err: Throwable? = null
        runWork(work, values, result) { e, _ -> err = e }
        err?.let { throw it }
    }
}

/**
 * Runs [work] (an inverse gets its handler's [result]) and calls [onEnd] once: (null, the reported result) on ok, (the
 * error, null) on fail or on a throw before the end. Later reports are ignored.
 */
internal fun runWork(work: Work, v: Values, result: Any?, onEnd: (Throwable?, Any?) -> Unit) {
    val ended = AtomicBoolean(false)
    val c = object : Completion {
        override fun ok() = ok(null)
        override fun ok(result: Any?) { if (ended.compareAndSet(false, true)) onEnd(null, result) }
        override fun fail(error: Throwable) { if (ended.compareAndSet(false, true)) onEnd(error, null) }
    }
    try { work.body(v, result, c) } catch (e: Exception) { c.fail(e) }
}

/** Runs validated calls. Availability is checked again here, against the screen the user is on now. */
class Executor(private val registry: Registry) {
    private companion object {
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MM-yyyy")
        val DAY_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm")
    }

    fun preview(call: MapResult.Call): String {
        val a = requireNotNull(registry.action(call.action)) { "unknown action '${call.action}'" }
        return if (call.values.isEmpty()) a.description else a.description + ": " + call.values.entries.joinToString(", ") { "${it.key} ${show(a.param(it.key)?.type, it.value)}" }
    }

    /** As stored, except a date as DD-MM-YYYY ("04-12-2026"), a date-time as "04-12-2026 09:00" and a duration in h / min / s. */
    private fun show(t: ParamType?, v: String): String = when (t) {
        ParamType.Date -> runCatching { LocalDate.parse(v).format(DAY) }.getOrDefault(v)
        ParamType.DateTime -> runCatching { LocalDateTime.parse(v).format(DAY_TIME) }.getOrDefault(v.replace('T', ' '))
        ParamType.Duration -> v.toLongOrNull()?.let(Durations::show) ?: v
        is ParamType.Choice -> t.label(v)
        else -> v
    }

    private fun check(call: MapResult.Call, screen: String, confirmed: Boolean): Pair<ActionSpec?, ExecResult?> {
        val a = registry.action(call.action) ?: return null to ExecResult.Blocked("unknown action '${call.action}'")
        if (screen !in registry.screens || !a.availableOn(screen)) return a to ExecResult.Blocked("'${a.name}' is not available on '$screen'")
        if (a.needsConfirm && !confirmed) return a to ExecResult.NeedsConfirm
        return a to null
    }

    /**
     * Runs the handler and calls [onEnd] once with the result: at once for a check that fails or a synchronous handler;
     * for [ActionSpec.isAsync] when the handler reports (possibly from another thread). Done only after the handler's ok.
     * Timeouts are the caller's (it has the clock): see [ActionSpec.timeoutMs].
     */
    fun execute(call: MapResult.Call, screen: String, confirmed: Boolean, onEnd: (ExecResult) -> Unit) {
        val (a, stop) = check(call, screen, confirmed)
        if (stop != null) return onEnd(stop)
        val v = Values(a!!, call.values)
        runWork(a.handler, v, null) { e, r -> onEnd(e?.let { ExecResult.Failed(it) } ?: ExecResult.Done(a.inverse?.let { Undo(it, v, a.timeoutMs, r) })) }
    }

    /** Synchronous handlers only; an async one is Blocked here (nothing runs): use the [onEnd] form. */
    fun execute(call: MapResult.Call, screen: String, confirmed: Boolean = false): ExecResult {
        val (a, stop) = check(call, screen, confirmed)
        if (stop != null) return stop
        if (a!!.isAsync) return ExecResult.Blocked("'${a.name}' finishes asynchronously; use execute(call, screen, confirmed, onEnd)")
        var r: ExecResult? = null
        execute(call, screen, confirmed) { r = it }
        return r!!
    }
}

/** One command from sentence to the result the bar shows: available actions -> guard -> mapper -> validator. */
class Galvanizer(
    val registry: Registry,
    private val mapper: Mapper,
    /** Checked before the mapper ([NegationGuard]); on by default. */
    val guard: NegationGuard = NegationGuard(),
    /** The time of day for the validator (a time already passed today is asked); null: no clock. */
    private val now: () -> LocalTime? = { LocalTime.now() },
    private val today: () -> LocalDate = { LocalDate.now() }, // last, so `Galvanizer(reg, mapper) { day }` still sets it
) {
    val executor = Executor(registry)

    fun propose(sentence: String, screen: String): MapResult {
        val available = registry.available(screen)
        if (available.isEmpty()) return MapResult.None
        guard.check(sentence)?.let { return it }
        val d = today()
        return Validator.validate(mapper.map(sentence, available, d), sentence, available, d, now = now())
    }

    companion object {
        /** Setup findings as messages (log them at startup), every severity; see [checkAll]. */
        fun check(registry: Registry, mainThreadHandlers: Boolean = false): List<String> = checkAll(registry, mainThreadHandlers).map { it.message }

        /**
         * Setup findings for [registry], with a severity. 0.8.0 adds the guided rules: a non-guided action with
         * [GUIDED_NOTE_AT] or more required params plus requires edges gets a NOTE, with [GUIDED_ERROR_AT] or more an ERROR;
         * guided actions are exempt. In a guided action an optional param without a default or `none` is an ERROR, more
         * than [GUIDED_FIELD_LIMIT] params a WARNING, and one required param without edges a NOTE. Requires cycles of
         * any length are ERRORs. galvanizer-android throws on an ERROR in debug builds and logs it in release.
         */
        fun checkAll(registry: Registry, mainThreadHandlers: Boolean = false): List<Finding> = registry.actions.flatMap { a ->
            val w = ArrayList<Finding>()
            fun f(sev: Severity, m: String) { w += Finding(sev, a.name, m) }
            // 0.9.0: a name that sounds destructive needs a preview and Confirm
            a.name.lowercase().split(Regex("[^a-z0-9]+")).firstOrNull { it in DESTRUCTIVE_WORDS }?.takeIf { !a.needsConfirm }?.let {
                f(Severity.WARNING, "action '${a.name}' sounds destructive ('$it') but has neither destructive() nor confirm(): add one so the bar asks before it runs")
            }
            // 0.9.0: [mainThreadHandlers] (the Android bar): a plain handler or inverse runs on the main thread
            if (mainThreadHandlers) {
                if (!a.handler.async) f(Severity.WARNING, "action '${a.name}' has a plain handler { }: the Android bar runs it on the main thread; use handlerSuspend { } for database, file or network work")
                if (a.inverse?.async == false) f(Severity.WARNING, "action '${a.name}' has a plain inverse { }: the Android bar runs it on the main thread; use inverseSuspend { } for database, file or network work")
            }
            if (a.examples.isEmpty()) f(Severity.WARNING, "action '${a.name}' has no examples: add examples(\"...\") so the bar can show users what to say")
            for ((d, n) in a.requires) {
                val dp = a.param(d); val np = a.param(n)
                if (dp == null || np == null) { f(Severity.ERROR, "action '${a.name}': requires($d, $n) names an unknown param"); continue }
                if (dp.required) f(Severity.WARNING, "action '${a.name}': requires($d, $n): '$d' is required, so '$n' is always needed: make '$n' required instead")
                if (np.required) f(Severity.WARNING, "action '${a.name}': requires($d, $n): '$n' is already required, the constraint does nothing")
                if (a.requires.any { it.first == n && it.second == d }) f(Severity.ERROR, "action '${a.name}': requires($d, $n) and requires($n, $d) form a cycle")
            }
            longCycle(a)?.let { f(Severity.ERROR, "action '${a.name}': requires form a cycle: ${it.joinToString(" -> ")}") }
            for (p in a.params) {
                val t = p.type as? ParamType.Choice ?: continue
                val owners = t.options.flatMap { o -> t.phrases(o).map { it to o } }.groupBy({ it.first }, { it.second })
                owners.filterValues { it.distinct().size > 1 }.forEach { (ph, os) -> f(Severity.WARNING, "action '${a.name}': choice '${p.name}': '$ph' names ${os.distinct().joinToString(" and ")}") }
            }
            val count = a.params.count { it.required } + a.requires.size
            if (!a.guided) {
                if (count >= GUIDED_ERROR_AT) f(Severity.ERROR, "action '${a.name}': $count required values (required params plus requires) is too many for one " +
                    "sentence and one question: add guided(), or make some values optional with a default")
                else if (count >= GUIDED_NOTE_AT) f(Severity.NOTE, "action '${a.name}': $count required values (required params plus requires): guided is recommended")
            } else {
                a.params.filter { !it.required && !it.hasDefault }.forEach {
                    f(Severity.ERROR, "action '${a.name}' is guided: optional param '${it.name}' needs a default or none = \"...\" (shown in the summary)")
                }
                if (a.params.size > GUIDED_FIELD_LIMIT) f(Severity.WARNING, "action '${a.name}' is guided with ${a.params.size} params: more than $GUIDED_FIELD_LIMIT is a long form")
                if (count == 1 && a.requires.isEmpty()) f(Severity.NOTE, "action '${a.name}': guided with one required value adds nothing; a single sentence does the same")
            }
            w
        }

        /** A requires cycle of three or more params (two-way ones are reported per edge above), or null. */
        private fun longCycle(a: ActionSpec): List<String>? {
            val next = a.requires.groupBy({ it.first }, { it.second })
            fun walk(start: String, at: String, path: List<String>): List<String>? {
                for (n in next[at].orEmpty()) {
                    if (n == start && path.size >= 3) return path + n
                    if (n !in path) walk(start, n, path + n)?.let { return it }
                }
                return null
            }
            return next.keys.sorted().firstNotNullOfOrNull { walk(it, it, listOf(it)) }
        }
    }
}

/** 0.9.0: words in an action's name that need destructive() or confirm() (a [Galvanizer.checkAll] WARNING otherwise). */
val DESTRUCTIVE_WORDS = setOf("delete", "remove", "cancel")

/** Required params plus requires edges at which a non-guided action gets a NOTE ("guided is recommended"). */
const val GUIDED_NOTE_AT = 3
/** ... and an ERROR (one sentence and one question cannot carry them). */
const val GUIDED_ERROR_AT = 6
/** More params than this in a guided action: a WARNING. */
const val GUIDED_FIELD_LIMIT = 12

enum class Severity { NOTE, WARNING, ERROR }

/** One [Galvanizer.checkAll] result: [action] is the action it is about. */
data class Finding(val severity: Severity, val action: String, val message: String)
