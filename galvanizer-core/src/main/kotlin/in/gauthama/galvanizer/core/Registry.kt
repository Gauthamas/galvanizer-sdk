package `in`.gauthama.galvanizer.core

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Parameter types. [Text] must appear in the user's sentence; the others are parsed. Date, time, date-time and duration
 * values are read from the sentence (the model's value only picks which one was meant); see Validator.
 */
sealed interface ParamType {
    object Text : ParamType
    object Number : ParamType
    object Date : ParamType
    /** A time of day, stored "HH:mm" ([Values.time]). */
    object Time : ParamType
    /** A date with a time, stored "yyyy-MM-ddTHH:mm" ([Values.dateTime]); the time is never dropped. */
    object DateTime : ParamType
    /** A length of time, stored in whole seconds ([Values.duration] gives a java.time.Duration). */
    object Duration : ParamType
    /**
     * One of [options] (lowercase). [labels]: option -> how it is shown (preview, option chips), e.g. "weekly" ->
     * "Every week". [aliases]: option -> more phrases that mean it ("each week"). A label also counts as an alias.
     */
    data class Choice(val options: List<String>, val labels: Map<String, String> = emptyMap(), val aliases: Map<String, List<String>> = emptyMap()) : ParamType {
        /** The label of [option], or the option itself. */
        fun label(option: String): String = labels[option] ?: option
        /** Every phrase that names [option]: itself, its label and its aliases, lowercase. */
        fun phrases(option: String): List<String> =
            (listOf(option) + listOfNotNull(labels[option]) + aliases[option].orEmpty()).map { it.lowercase().trim() }.filter { it.isNotEmpty() }.distinct()
    }
    /** One of the app's existing items of [kind] (e.g. "plant"), read live from the registry's `items(kind) { ... }`. */
    class Item(val kind: String, /** The current items (0.9.0: public, so a host can start a live source). */ val list: () -> List<String>) : ParamType {
        override fun equals(other: Any?) = other is Item && other.kind == kind
        override fun hashCode() = kind.hashCode()
        override fun toString() = "Item($kind)"
    }
}

/**
 * @param label how the param is named in a question ("what to buy"); default: the name with spaces.
 * @param example a sample answer used in the question ("soap"); default by type (date "today", number "2", choice: the
 *   first option, text: the label in angle brackets).
 * @param default optional params only: the value used when the user gave none (a date default is parsed, e.g. "today").
 */
data class ParamSpec(
    val name: String, val type: ParamType, val required: Boolean, val label: String, val example: String, val default: String? = null,
    /** Date and DateTime params: which dates are allowed and how "friday" or "dec 3" is read. */
    val direction: DateDirection = DateDirection.Future,
    /**
     * Optional params only (0.8.0): "nothing set" is this param's declared default, shown with this label ("No note") in
     * a guided summary. The handler sees no value, as for any optional param without a default.
     */
    val noneLabel: String? = null,
    /**
     * Optional params only (0.9.2): like [noneLabel], but read each time the guided summary is shown, so it can name
     * what the app holds now ("Food", the category already on the form). It gets the values said so far (param name to
     * value), so it can name a default that depends on them ("Bank", the first account other than the one said).
     * Null or blank: [noneLabel], else "Not set".
     */
    val noneLabelOf: ((said: Map<String, String>) -> String?)? = null,
) {
    /** An optional param with a declared default: a [default] value, [noneLabel] or [noneLabelOf]. */
    val hasDefault: Boolean get() = default != null || noneLabel != null || noneLabelOf != null
}

/**
 * Which dates a date param takes.
 * - [Future] (default): today or later; "friday" is the next Friday. A past date ("yesterday", "last friday", a date
 *   gone by) is asked again: "a past date is not allowed here".
 * - [Past]: today or earlier; "friday" is the last Friday. A future date is asked again.
 * - [Nearest]: any date; "friday" is the nearer of the next and the last Friday (the next one on a tie).
 */
enum class DateDirection { Future, Past, Nearest }

/**
 * Ends an async handler or inverse ([ActionBuilder.handlerAsync], [ActionBuilder.inverseAsync]). Call [ok] or [fail] once,
 * from any thread; later calls are ignored.
 */
interface Completion {
    fun ok()
    fun fail(error: Throwable)
    /** 0.9.0: ok with the handler's [result], which the inverse receives ([Handled.inverse]). */
    fun ok(result: Any?) = ok()
}

/**
 * App work: a handler or an inverse. Synchronous work ends when it returns; async work when it calls its [Completion].
 * [body] gets the values and, for an inverse, the result its handler reported (null for a handler).
 */
internal class Work(val async: Boolean, val body: (Values, Any?, Completion) -> Unit)

/**
 * 0.9.0: a typed handle to a declared param, returned by `text(...)`, `date(...)`, ...; read it in the handler with
 * `v[handle]`. A wrong name or type is then a compile error. [Req]: the handler always has a value; [Opt]: it may not.
 */
sealed class Param<T>(val name: String, internal val action: String, internal val read: (String) -> T) {
    /** Set when [Req.optional] replaced this handle: using it is then an error with this message. */
    @Volatile internal var replaced: String? = null
}

/** A value the handler always has: a required param, or an optional one with a default ([default]). `v[p]` is never null. */
class Req<T> internal constructor(name: String, action: String, read: (String) -> T, private val owner: ActionBuilder) : Param<T>(name, action, read) {
    /**
     * Makes the param optional: use the returned handle (`v[p]` may be null). [none] (guided actions): the label of
     * "nothing set" in the summary ("No note"). This handle stops working.
     */
    fun optional(none: String? = null): Opt<T> {
        owner.makeOptional(name, null, none)
        replaced = "param '$name' of '$action' was made optional: use the handle optional() returned"
        return Opt(name, action, read)
    }
    /**
     * 0.9.2: makes the param optional; [none] gives the summary label of "nothing set" each time the summary is shown
     * (what the app holds now). This handle stops working.
     */
    fun optional(none: () -> String?): Opt<T> {
        owner.makeOptional(name, null, null) { none() }
        replaced = "param '$name' of '$action' was made optional: use the handle optional() returned"
        return Opt(name, action, read)
    }
    /**
     * 0.9.2: like `optional { }`, but [none] also gets the values said so far (param name to value, as the summary
     * holds them), for a default that depends on another value: `optionalShowing { said -> otherThan(said["from"]) }`.
     * This handle stops working.
     */
    fun optionalShowing(none: (said: Map<String, String>) -> String?): Opt<T> {
        owner.makeOptional(name, null, null, none)
        replaced = "param '$name' of '$action' was made optional: use the handle optionalShowing() returned"
        return Opt(name, action, read)
    }
    /** Makes the param optional with [value] when the user gives none ("never", "today"); `v[p]` stays non-null. */
    fun default(value: String): Req<T> { owner.makeOptional(name, value, null); return this }
}

/** An optional value: `v[p]` is null when the user gave none. */
class Opt<T> internal constructor(name: String, action: String, read: (String) -> T) : Param<T>(name, action, read)

/**
 * 0.9.0: what a handler declaration returns: chain the inverse to it, and the inverse receives the handler's result
 * (`handler { v -> save(v[title]) }.inverse { _, id -> delete(id) }`), so the app does not keep it itself.
 */
class Handled<R> internal constructor(private val b: ActionBuilder) {
    @Suppress("UNCHECKED_CAST")
    fun inverse(block: (Values, R) -> Unit) = b.setInverse(Work(false) { v, r, c -> block(v, r as R); c.ok() })
    @Suppress("UNCHECKED_CAST")
    fun inverseAsync(block: (Values, R, Completion) -> Unit) = b.setInverse(Work(true) { v, r, c -> block(v, r as R, c) })
}

/** 0.9.0: the screen of a registry that declares none (`screens(...)` is optional); every action is available on it. */
const val DEFAULT_SCREEN = "main"

/**
 * 0.9.0: a failure with a message for the user ("Couldn't do that: <message>"). Throw it with [fail] from a handler or an
 * inverse; any other exception is shown through [failureMessage].
 */
class ActionFailure(message: String) : Exception(message)

/** 0.9.0: ends a handler or inverse as Failed with [message], shown to the user as it is. */
fun fail(message: String): Nothing = throw ActionFailure(message)

/**
 * 0.9.0: the text the bar shows for a failed handler or inverse: an [ActionFailure]'s own message; a cancelled one as
 * stopped; anything else as an unexpected error with its type and message (never empty).
 */
fun failureMessage(error: Throwable): String = when (error) {
    is ActionFailure -> error.message ?: "failed"
    is java.util.concurrent.CancellationException -> "it was stopped before it finished"
    is java.util.concurrent.TimeoutException -> error.message ?: "it did not finish in time"
    else -> "an unexpected error in the app (${error.javaClass.simpleName}${error.message?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""})"
}

/** Default time an action's handler (or inverse) has to finish: [ActionBuilder.timeoutMs]. */
const val DEFAULT_TIMEOUT_MS = 10_000L

class ActionSpec internal constructor(
    val name: String,
    val description: String,
    val params: List<ParamSpec>,
    /** Screen ids where the action is available; empty = every screen. */
    val screens: Set<String>,
    /** Destructive actions always get a preview and confirm. */
    val destructive: Boolean,
    /** Sensitive but not destructive (lock, unlock, stop navigation): also a preview and confirm ([ActionBuilder.confirm]). */
    val confirm: Boolean,
    internal val handler: Work,
    internal val inverse: Work?,
    /** How long the handler (or the inverse) may take before the result is Failed. */
    val timeoutMs: Long,
    /** Sample sentences for the user interface (hints, help list, Try: line); never sent to the model. */
    val examples: List<String> = emptyList(),
    /** (dependent, needed) param pairs: when the dependent value is said, the needed one is asked if missing ([ActionBuilder.requires]). */
    val requires: List<Pair<String, String>> = emptyList(),
    /** 0.8.0: the bar asks the missing values one at a time, then shows a summary to confirm ([ActionBuilder.guided]). */
    val guided: Boolean = false,
) {
    val hasUndo: Boolean get() = inverse != null
    /** True when the call must be confirmed before the handler runs: [destructive] or [confirm]. */
    val needsConfirm: Boolean get() = destructive || confirm
    /** True when the handler reports its end through a [Completion]. */
    val isAsync: Boolean get() = handler.async
    fun param(name: String): ParamSpec? = params.firstOrNull { it.name == name }
    fun availableOn(screen: String): Boolean = screens.isEmpty() || screen in screens
}

class Registry internal constructor(val screens: Set<String>, val actions: List<ActionSpec>) {
    fun action(name: String): ActionSpec? = actions.firstOrNull { it.name == name }

    /** Actions available on [screen]: the only ones that go into the prompt. */
    fun available(screen: String): List<ActionSpec> {
        require(screen in screens) { "unknown screen '$screen'" }
        return actions.filter { it.availableOn(screen) }
    }
}

private val READ_TEXT: (String) -> String = { it }
private val READ_NUMBER: (String) -> Double = { it.toDouble() }
private val READ_DATE: (String) -> LocalDate = { LocalDate.parse(it) }
private val READ_TIME: (String) -> LocalTime = { LocalTime.parse(it) }
private val READ_DATE_TIME: (String) -> LocalDateTime = { LocalDateTime.parse(it) }
private val READ_DURATION: (String) -> Duration = { Duration.ofSeconds(it.toLong()) }

@DslMarker annotation class GalvanizerDsl

/** Entry point: `val reg = galvanizer { screens("inbox"); action("archive", "Archive an email") { ... } }`. */
fun galvanizer(block: RegistryBuilder.() -> Unit): Registry = RegistryBuilder().apply(block).build()

@GalvanizerDsl
class RegistryBuilder internal constructor() {
    private val screens = LinkedHashSet<String>()
    private val actions = ArrayList<ActionBuilder>()
    private val itemLists = LinkedHashMap<String, () -> List<String>>()

    /** The current items of [kind], read each time a command is validated (e.g. `items("plant") { plants }`). */
    fun items(kind: String, list: () -> List<String>) { require(itemLists.put(kind, list) == null) { "duplicate items '$kind'" } }

    fun screens(vararg ids: String) { ids.forEach { require(screens.add(it)) { "duplicate screen '$it'" } } }

    fun action(name: String, description: String, block: ActionBuilder.() -> Unit) {
        require(actions.none { it.name == name }) { "duplicate action '$name'" }
        actions += ActionBuilder(name, description) { k -> requireNotNull(itemLists[k]) { "items('$k') must be declared before action '$name'" } }.apply(block)
    }

    /** 0.9.0: no `screens(...)` means one screen, [DEFAULT_SCREEN]. */
    internal fun build(): Registry {
        val all = if (screens.isEmpty()) setOf(DEFAULT_SCREEN) else screens.toSet()
        return Registry(all, actions.map { it.build(all) })
    }
}

@GalvanizerDsl
class ActionBuilder internal constructor(internal val name: String, private val description: String, private val itemList: (String) -> () -> List<String>) {
    private val params = ArrayList<ParamSpec>()
    private val screens = LinkedHashSet<String>()
    private var destructive = false
    private var confirm = false
    private var handler: Work? = null
    private var inverse: Work? = null
    private var timeoutMs = DEFAULT_TIMEOUT_MS
    private val examples = ArrayList<String>()
    private val requires = ArrayList<Pair<String, String>>()
    private var guided = false

    private fun add(name: String, type: ParamType, required: Boolean, label: String?, example: String?, default: String?, direction: DateDirection = DateDirection.Future,
                    none: String? = null) {
        require(params.none { it.name == name }) { "duplicate param '$name' in '${this.name}'" }
        require(default == null || !required) { "param '$name' in '${this.name}': only an optional param can have a default" }
        require(none == null || !required) { "param '$name' in '${this.name}': only an optional param can have none" }
        require(none == null || default == null) { "param '$name' in '${this.name}': give a default or none, not both" }
        require(none == null || none.isNotBlank()) { "param '$name' in '${this.name}': none needs a label, e.g. \"No note\"" }
        if (type is ParamType.Choice && default != null) require(default.lowercase() in type.options) { "default '$default' is not an option of '$name'" }
        if (type is ParamType.Choice) (type.labels.keys + type.aliases.keys).forEach { require(it in type.options) { "choice '$name': '$it' is not an option" } }
        val l = label ?: name.replace('_', ' ')
        val ex = example ?: when (type) {
            ParamType.Date -> "today"; ParamType.Number -> "2"; is ParamType.Choice -> type.options.first(); ParamType.Text -> "<$l>"
            ParamType.Time -> "7 pm"; ParamType.DateTime -> "friday 9 am"; ParamType.Duration -> "30 minutes"
            is ParamType.Item -> "<$l>" // the question uses the first current item instead (Validator.question)
        }
        params += ParamSpec(name, type, required, l, ex, default, direction, none?.trim())
    }

    /** The handle of the param just declared: [Req] when the handler always has a value, else [Opt]. */
    private fun <T> handle(name: String, read: (String) -> T): Param<T> {
        val p = params.last { it.name == name }
        return if (p.required || p.default != null) Req(name, this.name, read, this) else Opt(name, this.name, read)
    }
    @Suppress("UNCHECKED_CAST")
    private fun <T> req(name: String, read: (String) -> T): Req<T> = handle(name, read) as Req<T>

    /** [Req.optional] / [Req.default]: the same rules as declaring the param optional with a default or none. */
    internal fun makeOptional(param: String, default: String?, none: String?, noneOf: ((Map<String, String>) -> String?)? = null) {
        check(!built) { "action '$name' is already built" }
        val i = params.indexOfFirst { it.name == param }
        val p = params[i]
        require(p.required) { "param '$param' in '$name' is already optional" }
        require(none == null || none.isNotBlank()) { "param '$param' in '$name': none needs a label, e.g. \"No note\"" }
        val d = if (p.type is ParamType.Choice) default?.lowercase() else default
        if (d != null) {
            require(p.type !is ParamType.Item && p.type !is ParamType.DateTime) { "param '$param' in '$name': a ${p.type} param has no default" }
            if (p.type is ParamType.Choice) require(d in p.type.options) { "default '$default' is not an option of '$param'" }
            val spec = p.copy(required = false, default = d)
            require(Validator.defaultValue(spec, java.time.LocalDate.now()) != null) { "param '$param' in '$name': default '$default' is not a ${p.type}" }
        }
        params[i] = p.copy(required = false, default = d, noneLabel = none?.trim(), noneLabelOf = noneOf)
    }
    private var built = false

    // 0.9.0, typed: without `required` a param is required and its handle is a [Req]; `.optional()` or `.default(...)` after
    // it. The forms with `required` below are the older ones (their handle's value may be null).
    fun text(name: String, label: String? = null, example: String? = null): Req<String> =
        add(name, ParamType.Text, true, label, example, null).let { req(name, READ_TEXT) }
    fun number(name: String, label: String? = null, example: String? = null): Req<Double> =
        add(name, ParamType.Number, true, label, example, null).let { req(name, READ_NUMBER) }
    fun date(name: String, label: String? = null, example: String? = null, direction: DateDirection = DateDirection.Future): Req<LocalDate> =
        add(name, ParamType.Date, true, label, example, null, direction).let { req(name, READ_DATE) }
    fun time(name: String, label: String? = null, example: String? = null): Req<LocalTime> =
        add(name, ParamType.Time, true, label, example, null).let { req(name, READ_TIME) }
    fun dateTime(name: String, label: String? = null, example: String? = null, direction: DateDirection = DateDirection.Future): Req<LocalDateTime> =
        add(name, ParamType.DateTime, true, label, example, null, direction).let { req(name, READ_DATE_TIME) }
    fun duration(name: String, label: String? = null, example: String? = null): Req<Duration> =
        add(name, ParamType.Duration, true, label, example, null).let { req(name, READ_DURATION) }
    fun item(name: String, kind: String = name, label: String? = null, example: String? = null): Req<String> =
        add(name, ParamType.Item(kind, itemList(kind)), true, label ?: kind, example, null).let { req(name, READ_TEXT) }
    fun choice(name: String, vararg options: String, label: String? = null, example: String? = null,
               labels: Map<String, String> = emptyMap(), aliases: Map<String, List<String>> = emptyMap()): Req<String> {
        require(options.isNotEmpty()) { "choice '$name' needs options" }
        add(name, ParamType.Choice(options.map { it.lowercase() }, labels.mapKeys { it.key.lowercase() }, aliases.mapKeys { it.key.lowercase() }),
            true, label, example, null)
        return req(name, READ_TEXT)
    }

    // [none] (0.8.0, optional params): "nothing set" is the declared default, shown with this label in a guided summary.
    fun text(name: String, required: Boolean, label: String? = null, example: String? = null, default: String? = null, none: String? = null): Param<String> =
        add(name, ParamType.Text, required, label, example, default, none = none).let { handle(name, READ_TEXT) }
    fun number(name: String, required: Boolean, label: String? = null, example: String? = null, default: String? = null, none: String? = null): Param<Double> =
        add(name, ParamType.Number, required, label, example, default, none = none).let { handle(name, READ_NUMBER) }
    fun date(name: String, required: Boolean, label: String? = null, example: String? = null, default: String? = null,
             direction: DateDirection = DateDirection.Future, none: String? = null): Param<LocalDate> =
        add(name, ParamType.Date, required, label, example, default, direction, none).let { handle(name, READ_DATE) }
    /** A time of day ("7 pm", "19:00", "half past seven"); a time without am/pm is asked unless the sentence says which half. */
    fun time(name: String, required: Boolean, label: String? = null, example: String? = null, default: String? = null, none: String? = null): Param<LocalTime> =
        add(name, ParamType.Time, required, label, example, default, none = none).let { handle(name, READ_TIME) }
    /** A date with a time ("friday 9 am"); a time alone is today. */
    fun dateTime(name: String, required: Boolean, label: String? = null, example: String? = null, direction: DateDirection = DateDirection.Future,
                 none: String? = null): Param<LocalDateTime> =
        add(name, ParamType.DateTime, required, label, example, null, direction, none).let { handle(name, READ_DATE_TIME) }
    /** A length of time ("30 minutes", "1h30", "an hour and a half"), in whole seconds. */
    fun duration(name: String, required: Boolean, label: String? = null, example: String? = null, default: String? = null, none: String? = null): Param<Duration> =
        add(name, ParamType.Duration, required, label, example, default, none = none).let { handle(name, READ_DURATION) }
    /** A value that must match one of the existing items of [kind] (declared with `items(kind) { ... }`); 0.9.0: [kind] defaults to [name]. */
    fun item(name: String, kind: String = name, required: Boolean, label: String? = null, example: String? = null, none: String? = null): Param<String> =
        add(name, ParamType.Item(kind, itemList(kind)), required, label ?: kind, example, null, none = none).let { handle(name, READ_TEXT) }
    /**
     * One of [options]. [labels]: option -> the text shown for it (preview, option chips; e.g. "weekly" to "Every week");
     * [aliases]: option -> more phrases that mean it. Labels and aliases are matched like the options, and a phrase of an
     * option said in the sentence is taken when the model gave no value that matches.
     */
    fun choice(name: String, vararg options: String, required: Boolean, label: String? = null, example: String? = null, default: String? = null,
               labels: Map<String, String> = emptyMap(), aliases: Map<String, List<String>> = emptyMap(), none: String? = null): Param<String> {
        require(options.isNotEmpty()) { "choice '$name' needs options" }
        add(name, ParamType.Choice(options.map { it.lowercase() }, labels.mapKeys { it.key.lowercase() }, aliases.mapKeys { it.key.lowercase() }),
            required, label, example, default?.lowercase(), none = none)
        return handle(name, READ_TEXT)
    }

    /**
     * 0.8.0, explicit: after the first sentence the bar keeps every value it found, asks the missing required ones one at a
     * time (in declaration order; no model call), and ends with a summary card to confirm. Optional params are not asked:
     * each must declare a default or `none` (checked by [Galvanizer.check]) and is changed from the summary. Any number of
     * params. A first sentence that fills every required value goes straight to the summary, with the same call as single.
     */
    fun guided() { guided = true }

    /**
     * [dependent] is used only together with [needed] (e.g. a repeat needs a due date): when the user gives [dependent]
     * (not its default) and [needed] is missing, [needed] is asked for. Both must be params of this action.
     */
    fun requires(dependent: String, needed: String) { requires += dependent to needed }
    /** 0.9.0: [requires] with handles. */
    fun requires(dependent: Param<*>, needed: Param<*>) = requires(dependent.name, needed.name)

    fun availableOn(vararg screenIds: String) { screens += screenIds }
    fun destructive() { destructive = true }
    /** Sensitive but not destructive (lock, unlock, stop navigation): a preview and Confirm before the handler runs. */
    fun confirm() { confirm = true }
    /**
     * Runs on the main thread and is done when it returns. Slow work here blocks the bar: use [handlerAsync] (or the
     * suspend form in galvanizer-android) for database writes and network calls.
     */
    fun <R> handler(block: (Values) -> R): Handled<R> = setHandler(Work(false) { v, _, c -> c.ok(block(v)) })
    /**
     * Starts on the main thread and is done when it calls [Completion.ok] (or [Completion.fail]), from any thread. Done and
     * Undo are shown only after ok; no ok within [timeoutMs] ends the command as Failed. A throw before ok counts as fail.
     * 0.9.0: `ok(result)` hands a result to the inverse chained to the returned [Handled].
     */
    fun handlerAsync(block: (Values, Completion) -> Unit): Handled<Any?> = setHandler(Work(true) { v, _, c -> block(v, c) })
    /** Optional. Only an action with an inverse gets Undo. (0.9.0: to receive the handler's result, chain it: [Handled.inverse].) */
    fun inverse(block: (Values) -> Unit) = setInverse(Work(false) { v, _, c -> block(v); c.ok() })
    /** Optional async inverse; same contract as [handlerAsync]. */
    fun inverseAsync(block: (Values, Completion) -> Unit) = setInverse(Work(true) { v, _, c -> block(v, c) })

    private fun <R> setHandler(w: Work): Handled<R> { require(handler == null) { "action '$name' has two handlers" }; handler = w; return Handled(this) }
    internal fun setInverse(w: Work) { require(inverse == null) { "action '$name' has two inverses" }; inverse = w }
    /** Time the handler (and the inverse) may take; default [DEFAULT_TIMEOUT_MS]. */
    fun timeoutMs(ms: Long) { require(ms > 0) { "timeout of '$name' must be > 0" }; timeoutMs = ms }
    /**
     * Sample sentences a user could say for this action ("water the plant basil at 7pm", "water fern"), English, any
     * number. Shown in the bar (rotating hint, help list, the Try: line after no match); never sent to the model.
     */
    fun examples(vararg sentences: String) {
        sentences.forEach { s ->
            require(s.isNotBlank() && s.any { it.isLetter() }) { "example of '$name' must be a non-empty sentence: \"$s\"" }
            examples += s.trim()
        }
    }

    internal fun build(known: Set<String>): ActionSpec {
        built = true
        screens.forEach { require(it in known) { "action '$name' uses unknown screen '$it'" } }
        val h = requireNotNull(handler) { "action '$name' has no handler" }
        requires.forEach { (d, n) ->
            require(params.any { it.name == d } && params.any { it.name == n }) { "action '$name': requires($d, $n) names an unknown param" }
            require(d != n) { "action '$name': '$d' cannot require itself" }
        }
        return ActionSpec(name, description, params.toList(), screens.toSet(), destructive, confirm, h, inverse, timeoutMs, examples.toList(), requires.toList(), guided)
    }
}
