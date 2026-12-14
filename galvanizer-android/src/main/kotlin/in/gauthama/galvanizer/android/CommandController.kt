package `in`.gauthama.galvanizer.android

import `in`.gauthama.galvanizer.core.ActionSpec
import `in`.gauthama.galvanizer.core.ExecResult
import `in`.gauthama.galvanizer.core.Executor
import `in`.gauthama.galvanizer.core.GuidedSession
import `in`.gauthama.galvanizer.core.GuidedState
import `in`.gauthama.galvanizer.core.GuidedStep
import `in`.gauthama.galvanizer.core.Hints
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.Mapper
import `in`.gauthama.galvanizer.core.NegationGuard
import `in`.gauthama.galvanizer.core.ParamType
import `in`.gauthama.galvanizer.core.Registry
import `in`.gauthama.galvanizer.core.Undo
import `in`.gauthama.galvanizer.core.Validator
import `in`.gauthama.galvanizer.core.failureMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import `in`.gauthama.galvanizer.slm.SlmMapper
import `in`.gauthama.galvanizer.slm.SlmState
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import java.util.concurrent.Executor as JExecutor
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** What the controller needs from the bar (CommandBarView's host API). All calls on the main thread. */
interface BarUi {
    /**
     * Busy: a progress mark and a short label; the input (and Undo) unusable until the next non-busy call.
     * [onCancel] is given only while the model is thinking, never while a handler runs.
     */
    fun showBusy(message: String, onCancel: (() -> Unit)? = null)
    fun showMessage(message: String, action: Pair<String, () -> Unit>? = null)
    fun showConfirm(preview: String, onConfirm: () -> Unit, onCancel: () -> Unit)
    fun showChoices(prompt: String, choices: List<Pair<String, () -> Unit>>)
    fun showQuestion(question: String, onCancel: () -> Unit)
    fun setInput(text: String)
    fun clearCard()
    /**
     * 0.8.0, guided: a question with one button per option (they scroll) and [controls] (Back, Skip, Done, Cancel) in a
     * fixed row. Default: everything as choices.
     */
    fun showGuided(question: String, options: List<Pair<String, () -> Unit>>, controls: List<Pair<String, () -> Unit>>, announcement: String? = question) =
        showChoices(question, options + controls)
    /**
     * 0.8.0, guided: the summary, one button per line (tap to change), then Confirm and Cancel. Default: as choices.
     * [announcement] (both calls): what TalkBack says, or null for nothing (the same question drawn again).
     */
    fun showSummary(title: String, lines: List<Pair<String, () -> Unit>>, onConfirm: () -> Unit, onCancel: () -> Unit, announcement: String? = title) =
        showChoices(title, lines + listOf("Confirm" to onConfirm, "Cancel" to onCancel))
}

/**
 * One command at a time, sentence -> card: available actions -> guard -> mapper -> validator -> executor.
 * - Guard ([guard], on by default): a sentence that says not to do something, or to keep or leave something as it is,
 *   gets "Please say what you want to do" and the mapper does not run. The answer to a pending question is checked too.
 * - Call: run it; "Done: <preview>" (Undo only with an inverse) only after the handler reports success. Preview + Confirm
 *   first for a destructive action, an action marked confirm(), or every call when [confirmEveryCall] is on.
 * - Unsure: one button per candidate (picking one maps the sentence again with only that action); a reason with no
 *   candidates (the mapper's time limit) is shown as a message.
 * - None: "No matching action on this screen". With [hints], this and an Unsure without candidates get a line
 *   "Try: ..." with one or two examples of the screen's actions, the closest to what was typed first.
 * - Ask with an action: one pending call (action, values found, missing params) and one question with Cancel. The next
 *   input is one answer, checked against the answer text alone (Validator.answer; the model does not run). A date-time
 *   answer fills only the part still missing (the date said first is kept). All filled: the normal call path. One
 *   follow-up question only for a date-time (am/pm of the answer's time, or a time already passed today: tomorrow?).
 *   Otherwise the command is dropped ("Could not complete that, cancelled") and the typed text goes back into the input
 *   box. No other re-asks. The pending call is cleared on collapse, screen change, [pendingTimeoutMs],
 *   Cancel, or a new Ask. Bare ask (no action): "Please say the whole command", nothing kept.
 * - Guided action (0.8.0, [ActionSpec.guided]): a Call or an Ask for it starts a [GuidedSession] instead: each missing
 *   value is asked on its own card (option buttons, Back, Skip, Done, Cancel), every input is an answer to the current
 *   field (no model), and a summary with Confirm comes last. An answer that names an option, or the answer to a text
 *   field (taken as typed), skips the guard; any other answer the guard blocks counts as no value (an optional field keeps its default, a required one is asked again).
 *   The session ends on Cancel, collapse, a screen change, [guidedTimeoutMs] without input (reset by every keystroke,
 *   [onInputChanged], and tap), or after Confirm runs the handler.
 * Deadline ([DEFAULT_DEADLINE_MS], 11 s): independent of the mapper's own time limit (10 s by default), and one second
 * longer, so the mapper's limit ends a slow command first. Each command gets an id; past [deadlineMs] the card says
 * [deadlineMessage] and the command's late result is dropped (as is any result of a command that is no longer current).
 *
 * Handlers (and inverses) run one at a time. They are called on the main thread; an async handler's end may come from any
 * thread and is posted to [main]. While one runs ("Working…") a new command is rejected ("Still working on the last one",
 * its text back in the input box). No end within the action's timeout: Failed, with a message that the app may still
 * finish it, and no Undo; a later end is only logged. Collapse and screen change do not stop a running handler; its
 * result is still shown. A screen change cancels a visible Confirm card or list of choices.
 *
 * [main] runs on the UI thread (handlers too); [background] runs the blocking mapper; [timer] fires deadlines.
 */
class CommandController(
    val registry: Registry,
    private val mapper: Mapper,
    barUi: BarUi,
    private val screen: () -> String,
    private val main: JExecutor,
    private val background: JExecutor,
    private val timer: ScheduledExecutorService,
    private val today: () -> LocalDate = { LocalDate.now() },
    val deadlineMs: Long = DEFAULT_DEADLINE_MS,
    val pendingTimeoutMs: Long = 30_000,
    val deadlineMessage: String = "Took too long, try again",
    private val log: (String) -> Unit = {},
    /** Checked before the mapper and on every answer; [NegationGuard.OFF] to turn it off. */
    val guard: NegationGuard = NegationGuard(),
    /** Preview + Confirm before every call, not only destructive or confirm() actions. Off by default. */
    val confirmEveryCall: Boolean = false,
    /** Examples for the Try: line and the help list; null: neither. */
    val hints: Hints? = null,
    /** The Try: line after no match (needs [hints]). */
    val tryLine: Boolean = true,
    /** The time of day for the validator: a time already passed today is asked. Null: no clock. */
    private val now: () -> LocalTime? = { LocalTime.now() },
    /** Guided sessions: time without any input (keystroke, tap, answer) before the session is cancelled. */
    val guidedTimeoutMs: Long = DEFAULT_GUIDED_TIMEOUT_MS,
    /** The host app is debuggable: the message for a missing model file points to the Logcat command (see ModelFile). */
    private val debuggable: Boolean = false,
) {
    /** Called after [onScreenChanged] (the bar refreshes its hint). */
    var onScreenChange: (() -> Unit)? = null
    val executor = Executor(registry)
    /**
     * 0.9.0: the bar's scope, on [main]: `handlerSuspend { }` and `inverseSuspend { }` without a scope run here. [close] does
     * not cancel it: work that has started runs to its end (a save is not cut between its steps); its result is dropped.
     */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + main.asCoroutineDispatcher())
    /** `items(kind, flow)` are collected here; cancelled by [close]. */
    private val itemScope: CoroutineScope = CoroutineScope(SupervisorJob() + main.asCoroutineDispatcher())

    init {
        registry.actions.flatMap { it.params }.mapNotNull { (it.type as? ParamType.Item)?.list as? FlowItems }.distinct().forEach { it.start(itemScope) }
    }
    /** Id of the command whose result may still be shown; any other result is late and dropped. Main thread only. */
    private var current = 0L
    private var gettingReady = false

    private class Pending(val ask: MapResult.Ask, val screen: String, val expiry: ScheduledFuture<*>)
    private var pending: Pending? = null
        set(v) { field = v; askingChanged() }
    private var asking = false
    private fun askingChanged() { val a = pending != null || session != null; if (a != asking) { asking = a; onPendingChange?.invoke(a) } }

    /** A guided session: [token] marks its live card (older buttons do nothing); [expiry] is the no-input timer. */
    private class Session(val g: GuidedSession, val screen: String) {
        var token = Any(); var expiry: ScheduledFuture<*>? = null
        /** What was last said for TalkBack (with the step it was for): the same card drawn again is not said again. */
        var spoken: String? = null
    }
    private var session: Session? = null
        set(v) { field = v; askingChanged() }
    /** The guided session's step, or null when none is open (for tests and the host). */
    val guidedStep: GuidedStep? get() = session?.g?.step
    /** The open session's state and screen, kept by the host across rotation ([resumeGuided]). */
    fun guidedSnapshot(): Pair<GuidedState, String>? = session?.let { it.g.state to it.screen }
    /** Called when a question starts or stops waiting for its answer (the bar hides its example hints meanwhile). */
    var onPendingChange: ((Boolean) -> Unit)? = null
    /** True while a question waits for its one answer (for tests and the host). */
    val hasPending: Boolean get() = pending != null

    /** Id of the handler or inverse that is running (0: none). Main thread only. */
    private var working = 0L
    private var workSeq = 0L
    private var workLabel = ""
    /** True while a handler or an inverse runs (for tests and the host). */
    val isWorking: Boolean get() = working != 0L
    /** The last handler or inverse result, a timeout included (for tests and the host). */
    var lastResult: ExecResult? = null; private set

    private enum class Card { NONE, BUSY, MESSAGE, CONFIRM, CHOICES, QUESTION, GUIDED }
    private var card = Card.NONE
    /** The visible Confirm card or list of choices; its buttons act only while it is this one. */
    private var liveOffer: Any? = null
    /** True while the help list is the visible card. */
    private var helpOpen = false

    /** 0.8.1: set by [close]; the bar is gone, so nothing uses the model or shows a card any more. */
    @Volatile private var closed = false
    /** The model's state callback this controller installed (removed by [close]). */
    private var stateListener: ((SlmState) -> Unit)? = null

    /** Every card goes through here, so the controller knows which one is visible. After [close]: none. */
    private val ui = object : BarUi {
        private fun shown(c: Card): Boolean { card = c; liveOffer = null; helpOpen = false; return !closed }
        override fun showBusy(message: String, onCancel: (() -> Unit)?) { if (shown(Card.BUSY)) barUi.showBusy(message, onCancel) }
        override fun showMessage(message: String, action: Pair<String, () -> Unit>?) { if (shown(Card.MESSAGE)) barUi.showMessage(message, action) }
        override fun showConfirm(preview: String, onConfirm: () -> Unit, onCancel: () -> Unit) { if (shown(Card.CONFIRM)) barUi.showConfirm(preview, onConfirm, onCancel) }
        override fun showChoices(prompt: String, choices: List<Pair<String, () -> Unit>>) { if (shown(Card.CHOICES)) barUi.showChoices(prompt, choices) }
        override fun showQuestion(question: String, onCancel: () -> Unit) { if (shown(Card.QUESTION)) barUi.showQuestion(question, onCancel) }
        override fun setInput(text: String) { if (!closed) barUi.setInput(text) }
        override fun clearCard() { if (shown(Card.NONE)) barUi.clearCard() }
        override fun showGuided(question: String, options: List<Pair<String, () -> Unit>>, controls: List<Pair<String, () -> Unit>>, announcement: String?) {
            if (shown(Card.GUIDED)) barUi.showGuided(question, options, controls, announcement)
        }
        override fun showSummary(title: String, lines: List<Pair<String, () -> Unit>>, onConfirm: () -> Unit, onCancel: () -> Unit, announcement: String?) {
            if (shown(Card.GUIDED)) barUi.showSummary(title, lines, onConfirm, onCancel, announcement)
        }
    }

    private fun clearPending(why: String) {
        pending?.let { it.expiry.cancel(false); log("pending ${it.ask.action} cleared: $why") }
        pending = null
    }

    /** Backstop for the disabled bar: nothing new starts while a handler runs; [text] goes back into the input box. */
    private fun rejectWhileWorking(text: String?): Boolean {
        if (working == 0L) return false
        log("rejected while working${text?.let { ": $it" } ?: ""}")
        ui.showBusy("Still working on the last one")
        text?.let { ui.setInput(it) }
        return true
    }

    /** The current screen's actions, or none for a screen the registry does not know. */
    private fun screenActions(): List<ActionSpec> = runCatching { registry.available(screen()) }.getOrDefault(emptyList())

    /**
     * Bar expanded: load the model and build the prompt prefix of the current screen in the background, "Getting
     * ready…" until both are done (unless a command took over the card). Already loaded: the prefix only, no card.
     */
    fun onExpanded() {
        if (closed) return
        if (working != 0L) { ui.showBusy(workLabel); return } // collapse removed the card; the handler still runs
        val m = mapper as? SlmMapper ?: return
        if (m.state == SlmState.Ready) { model { it.warm(screenActions()) }; return }
        gettingReady = true
        ui.showBusy("Getting ready…")
        val listener: (SlmState) -> Unit = { s -> main.execute {
            if (closed) return@execute
            if (s == SlmState.Ready) model { it.warm(screenActions()) } // the screen may have changed while loading; no-op if cached
            if (gettingReady) when (s) {
                SlmState.Ready -> { gettingReady = false; ui.clearCard() }
                is SlmState.Failed -> {
                    gettingReady = false
                    // A missing file: the short message (the command is in Logcat, debuggable apps); else the cause.
                    ui.showMessage(ModelFile.barMessage(m.config.modelPath, debuggable)
                        ?: "The model could not load: ${s.error.message}")
                }
                else -> {}
            }
        } }
        stateListener = listener; m.onState = listener
        model { it.prepare(screenActions()) }
    }

    /**
     * A lifecycle call to the model (prepare, warm), never after [close]. A model the host closed without closing the
     * bar first refuses new work (its thread is stopped): that is logged, not thrown on the main thread (0.8.1).
     */
    private fun model(f: (SlmMapper) -> Unit) {
        if (closed) return
        val m = mapper as? SlmMapper ?: return
        try { f(m) } catch (e: java.util.concurrent.RejectedExecutionException) { log("model closed: ${e.javaClass.simpleName}") }
    }

    /**
     * 0.8.1: the bar is gone (the activity is destroyed; [GalvanizerBar.attach] calls this from onDestroy, before the
     * host's own onDestroy closes the model). A command still thinking is dropped and its result never runs; a
     * question, Confirm card, list of choices or guided session is cancelled; the model's state callback is removed;
     * afterwards nothing calls the model and no card is shown. A handler already running is not stopped. Main thread;
     * calling it again does nothing. The host closes the model itself, after this.
     */
    fun close() {
        if (closed) return
        current++; clearPending("closed"); endGuided("closed")
        gettingReady = false; liveOffer = null
        closed = true
        (mapper as? SlmMapper)?.let { m -> if (m.onState === stateListener) m.onState = null }
        stateListener = null
        itemScope.cancel("the bar closed") // 0.9.0: flow items stop; started handlers run on in [scope], results dropped
        log("closed")
    }

    /** True after [close] (for tests and the host). */
    val isClosed: Boolean get() = closed

    /**
     * Bar collapsed: a command still thinking is dropped (nothing runs unseen), and the pending question too. A running
     * handler is not stopped; its result shows on the card.
     */
    fun onCollapsed() {
        current++; clearPending("collapsed"); endGuided("collapsed")
        if (working == 0L) ui.clearCard()
    }

    /**
     * Voice input started: "Listening…" with Stop. A Confirm card or list of choices on screen is dropped (its buttons
     * no longer act); a pending question stays, so the spoken text can answer it.
     */
    fun showListening(onStop: () -> Unit) {
        if (card == Card.CONFIRM || card == Card.CHOICES) log("$card dropped: voice input")
        ui.showMessage("Listening…", "Stop" to onStop)
    }

    /**
     * A voice message on the card ("Didn't catch that, try again"). In a guided session the question stays, with the
     * message before it, so its buttons and controls are still there.
     */
    fun showVoiceMessage(message: String) { if (session != null) renderGuided(message) else ui.showMessage(message) }

    /** Transcripts to ask the recognizer for: 3 while a guided question with options waits, else 1 (as before). */
    fun voiceAlternatives(): Int = if ((session?.g?.step as? GuidedStep.Question)?.options?.isNotEmpty() == true) 3 else 1

    /** Among the recognizer's [texts] (best first): the first that names an option of the guided question, else the first. */
    fun chooseVoice(texts: List<String>): String = session?.g?.let { g -> texts.firstOrNull { g.isOption(it) } } ?: texts.first()

    /**
     * The host moved to another screen: the question, Confirm card or list of choices from the old screen is cancelled,
     * and the new screen's prompt prefix is built in the background if the model is loaded.
     */
    fun onScreenChanged() {
        if (closed) return
        model { it.warm(screenActions()) }
        if (pending != null) { clearPending("screen changed"); ui.clearCard() }
        if (session != null) endGuided("screen changed", "The screen changed, cancelled")
        if (card == Card.CONFIRM || card == Card.CHOICES) { log("$card cancelled: screen changed"); ui.showMessage("The screen changed, cancelled") }
        onScreenChange?.invoke()
    }

    /**
     * The help list: one button per example of the screen's actions, grouped by action, and one button with the name
     * and description for an action without examples. Tapping an example puts exactly that sentence in the input box;
     * nothing runs. Not while a handler runs. Called again
     * while the list is the visible card, it closes the list (the help control toggles it).
     */
    fun showHelp() {
        if (working != 0L) return
        val h = hints ?: return
        if (helpOpen) { ui.clearCard(); return }
        current++; gettingReady = false; clearPending("help shown"); endGuided("help shown")
        val actions = screenActions()
        if (actions.isEmpty()) { ui.showMessage("No actions on this screen"); return }
        ui.showChoices("What you can say here:", actions.flatMap { a ->
            val ex = h.examples(listOf(a))
            if (ex.isEmpty()) listOf("${a.name.replace('_', ' ')}: ${a.description}" to { ui.clearCard() })
            else ex.map { e -> "\"$e\"" to { ui.clearCard(); ui.setInput(e) } }
        })
        helpOpen = true
    }

    /** A second line, Try: "a" or "b", for [sentence] on [scr]; "" without hints or examples. */
    private fun tryLine(sentence: String, scr: String): String {
        if (!tryLine) return ""
        val ex = hints?.suggest(sentence, runCatching { registry.available(scr) }.getOrDefault(emptyList())).orEmpty()
        return if (ex.isEmpty()) "" else "\nTry: " + ex.joinToString(" or ") { "\"$it\"" }
    }

    fun submit(text: String) {
        if (closed) return
        if (rejectWhileWorking(text)) return
        session?.let { s ->
            if (s.screen != screen()) { endGuided("screen changed", "The screen changed, cancelled"); return }
            // an option of the question is no negation ("never"), nor is free text (a note "do not let the soil stay wet":
            // nothing runs before the summary shows it); any other blocked answer is no value
            val free = (s.g.step as? GuidedStep.Question)?.field?.type == ParamType.Text
            if (!free && !s.g.isOption(text) && guard.match(text) != null) { log("guided: guard on \"$text\": no value"); s.g.answer("no") }
            else s.g.answer(text)
            return renderGuided()
        }
        val p = pending
        if (p != null) {
            clearPending("answered")
            if (p.screen != screen()) { log("screen changed since the question"); return submit(text) }
            // a typed answer that is one of the question's options (by name, label or alias) is no negation: "never"
            if (!isOption(p.ask, text) && blocked(text)) return
            return answer(p.ask, text)
        }
        run(text) { actions, d -> Validator.validate(mapper.map(text, actions, d), text, actions, d, now = now()) }
    }

    /**
     * The one answer to a pending Ask: filled -> normal call path; a date-time's one follow-up question (am/pm, or a time
     * already passed) -> asked like any question; anything missing -> dropped, text back in the box.
     */
    private fun answer(ask: MapResult.Ask, text: String) {
        current++ // any command still running is superseded
        val filled = Validator.answer(ask, text, registry.available(screen()), today(), now = now())
        if (filled == null) { ui.showMessage("Could not complete that, cancelled"); ui.setInput(text); return }
        show(filled)
    }

    /** An option button of a question: the answer, without the guard (a fixed option such as "Never" is no negation). */
    private fun pick(ask: MapResult.Ask, option: String) {
        val p = pending
        if (p == null || p.ask !== ask) { log("stale option ignored"); return }
        clearPending("option $option")
        if (p.screen != screen()) { ui.showMessage("The screen changed, cancelled"); return }
        answer(ask, option)
    }

    /**
     * [text] is exactly one of [ask]'s options (case and end punctuation aside): an item's name, or a choice option,
     * its label or an alias. Only params asked with options count.
     */
    private fun isOption(ask: MapResult.Ask, text: String): Boolean {
        val t = text.trim().trimEnd('.', '!', '?').trim().lowercase().replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return false
        val a = ask.action?.let { registry.action(it) }
        return ask.options.any { (name, opts) ->
            opts.any { it.trim().lowercase() == t } ||
                (a?.param(name)?.type as? ParamType.Choice)?.let { c -> c.options.any { t in c.phrases(it) } } == true
        }
    }

    /** The guard's check: blocked -> its reason on the card, nothing runs (any command still thinking is superseded). */
    private fun blocked(sentence: String): Boolean {
        val m = guard.match(sentence) ?: return false
        current++; gettingReady = false
        log("guard: \"$sentence\" (${m.pattern.take(40)})")
        ui.showMessage(NegationGuard.REASON)
        return true
    }

    private fun run(sentence: String, only: String? = null, f: (List<ActionSpec>, LocalDate) -> MapResult) {
        if (closed) return
        if (rejectWhileWorking(null)) return
        if (only == null && blocked(sentence)) return // a choice re-runs a sentence that already passed
        val id = ++current
        val scr = screen()
        gettingReady = false
        ui.showBusy("Thinking…") { if (current == id) { current++; log("command $id: cancelled"); ui.showMessage("Cancelled") } }
        timer.schedule({ main.execute {
            if (current == id) { current++; log("command $id: deadline $deadlineMs ms"); ui.showMessage(deadlineMessage) }
        } }, deadlineMs, TimeUnit.MILLISECONDS)
        background.execute {
            if (closed) return@execute // closed while queued: the model is not asked (it may be closed too)
            val r = runCatching {
                val d = today()
                val actions = registry.available(scr).filter { only == null || it.name == only }
                if (actions.isEmpty()) MapResult.None else f(actions, d)
            }
            main.execute {
                if (closed || current != id) { log("command $id: late result dropped (${r.getOrNull() ?: r.exceptionOrNull()})"); return@execute }
                current++ // done: nothing else may show for it
                if (scr != screen()) { ui.showMessage("The screen changed, command dropped"); return@execute }
                r.fold({ show(it, sentence, scr) }, { ui.showMessage("Something went wrong: ${it.message}") })
            }
        }
    }

    /** Shows a Confirm card or list of choices whose buttons act only while it is still the visible one, on [scr]. */
    private fun offer(scr: String, show: (guard: (() -> Unit) -> () -> Unit) -> Unit) {
        val o = Any()
        show { act -> {
            when {
                liveOffer !== o -> log("stale button ignored")
                scr != screen() -> ui.showMessage("The screen changed, cancelled")
                else -> { liveOffer = null; act() }
            }
        } }
        liveOffer = o
    }

    private fun show(r: MapResult, sentence: String = "", scr: String = screen()) {
        when (r) {
            is MapResult.Call -> {
                val a = registry.action(r.action)!!
                if (a.guided) startGuided(a, r, scr)
                else if (a.needsConfirm || confirmEveryCall) confirm(r, scr) else execute(r, false)
            }
            is MapResult.Unsure ->
                if (r.candidates.isEmpty()) ui.showMessage((r.reason ?: "Not sure what you meant") + tryLine(sentence, scr))
                else offer(scr) { guard -> ui.showChoices(r.reason ?: "Did you mean:", r.candidates.map { c ->
                    (registry.action(c)?.description ?: c) to guard {
                        run(sentence, c) { actions, d -> Validator.validate(mapper.map(sentence, actions, d), sentence, actions, d, now = now()) }
                    }
                }) }
            MapResult.None -> ui.showMessage("No matching action on this screen" + tryLine(sentence, scr))
            is MapResult.Ask ->
                if (r.action == null || r.missing.isEmpty()) ui.showMessage("Please say the whole command")
                else if (r.action?.let { registry.action(it) }?.guided == true) startGuided(registry.action(r.action!!)!!, r, scr)
                else {
                    clearPending("replaced by a new question")
                    val expiry = timer.schedule({ main.execute {
                        if (pending?.ask === r) { clearPending("timeout ${pendingTimeoutMs} ms"); ui.clearCard() }
                    } }, pendingTimeoutMs, TimeUnit.MILLISECONDS)
                    pending = Pending(r, scr, expiry)
                    // 0.7.0: an item or choice asked with options gets one button per option (typing still answers)
                    val a = r.action?.let { registry.action(it) }
                    val opts = r.missing.firstNotNullOfOrNull { m ->
                        a?.param(m)?.takeIf { it.type is ParamType.Item || it.type is ParamType.Choice }?.let { r.options[m] }
                    }.orEmpty()
                    if (opts.isEmpty()) ui.showQuestion(r.question) { clearPending("cancelled"); ui.showMessage("Cancelled") }
                    else ui.showChoices(r.question, opts.map { o -> o to { pick(r, o) } } +
                        ("Cancel" to { if (pending?.ask === r) { clearPending("cancelled"); ui.showMessage("Cancelled") } }))
                }
        }
    }

    // ---- guided sessions (0.8.0) ----

    private fun startGuided(a: ActionSpec, first: MapResult, scr: String) {
        clearPending("guided session")
        endGuided("replaced")
        session = Session(GuidedSession.start(a, first, today, now, Locale.getDefault()), scr)
        log("guided ${a.name}: started")
        renderGuided()
    }

    /** A session kept by the host across rotation; nothing when the action is gone or not on this screen. */
    fun resumeGuided(state: GuidedState, scr: String) {
        val a = registry.action(state.action) ?: return
        if (scr != screen() || !a.availableOn(scr)) { log("guided ${a.name}: not resumed, screen changed"); return }
        val g = GuidedSession.restore(a, state, today, now, Locale.getDefault()) ?: return
        endGuided("replaced")
        session = Session(g, scr)
        log("guided ${a.name}: resumed")
        renderGuided()
    }

    /** The session is gone with the process (the host found its mark after a restart): say so once. */
    fun guidedLost() = ui.showMessage("The form was closed when the app restarted. Please start again.")

    /** Any typing in the field: the session's no-input timer starts again. */
    fun onInputChanged() { session?.let { touch(it) } }

    private fun touch(s: Session) {
        s.expiry?.cancel(false)
        s.expiry = timer.schedule({ main.execute {
            if (session === s) endGuided("timeout $guidedTimeoutMs ms", "No answer for ${guidedTimeoutMs / 1000} seconds, cancelled")
        } }, guidedTimeoutMs, TimeUnit.MILLISECONDS)
    }

    private fun endGuided(why: String, message: String? = null) {
        val s = session ?: return
        s.expiry?.cancel(false)
        session = null
        log("guided ${s.g.action.name}: ended, $why")
        message?.let { ui.showMessage(it) }
    }

    /**
     * Shows the session's step, with [extra] (a voice message) first; a button acts only while its card is the live one
     * and the screen is the same. TalkBack hears each question once: "Care task, 2 of 4, 10 options" (a re-ask: its
     * reason first); drawing the same card again says nothing.
     */
    private fun renderGuided(extra: String? = null) {
        val s = session ?: return
        touch(s)
        val tok = Any(); s.token = tok
        fun act(f: () -> Unit): () -> Unit = {
            when {
                session !== s || s.token !== tok -> log("stale guided button ignored")
                s.screen != screen() -> endGuided("screen changed", "The screen changed, cancelled")
                else -> { f(); renderGuided() }
            }
        }
        when (val st = s.g.step) {
            is GuidedStep.Question -> {
                val controls = buildList {
                    if (st.canBack) add("Back" to act { s.g.back() })
                    if (st.canSkip) add("Skip" to act { s.g.skip() })
                    if (st.canDone) add("Done" to act { s.g.done() })
                    add("Cancel" to act { s.g.cancel() })
                }
                val label = st.field.label.replaceFirstChar { it.uppercase() }
                val head = if (st.number == 0) "$label, now ${s.g.display(st.field)}" else "$label, ${st.number} of ${st.total}"
                val tail = if (st.options.isEmpty()) st.text.substringAfter(". ", "").takeIf { it.isNotEmpty() }?.let { ". $it" } ?: ""
                    else ", ${st.options.size} option${if (st.options.size == 1) "" else "s"}"
                val say = listOfNotNull(extra, st.note, head + tail).joinToString(" ")
                ui.showGuided(listOfNotNull(extra, st.note, st.text).joinToString(" "), st.options.map { o -> o.label to act { s.g.pick(o.value) } }, controls,
                    announce(s, say))
            }
            is GuidedStep.Summary -> {
                val title = listOfNotNull(extra, st.note, "${st.title}: check, then Confirm").joinToString(" ")
                ui.showSummary(title, st.lines.map { l -> "${l.label}: ${l.value}" to act { s.g.change(l.field) } },
                    onConfirm = act { s.g.confirm() }, onCancel = act { s.g.cancel() },
                    announcement = announce(s, listOfNotNull(extra, st.note, "Summary, ${st.title}, ${st.lines.size} values. Check, then Confirm.").joinToString(" ")))
            }
            is GuidedStep.Finished -> { endGuided("confirmed"); execute(st.call, true) }
            is GuidedStep.Cancelled -> endGuided(st.reason, st.reason)
        }
    }

    /** [say] for TalkBack unless it was the last thing said for this same step (same field, same re-ask). */
    private fun announce(s: Session, say: String): String? {
        val key = "${s.g.state.current}#${s.g.state.retries}#$say"
        return if (key == s.spoken) null else { s.spoken = key; say }
    }

    private fun confirm(c: MapResult.Call, scr: String) = offer(scr) { guard ->
        ui.showConfirm(executor.preview(c), onConfirm = guard { execute(c, true) }, onCancel = guard { ui.showMessage("Cancelled") })
    }

    /**
     * Runs app work (a handler or an inverse) with a timeout: busy [label] until it ends, then [end] with its result on the
     * main thread. A result after the timeout, or a second one, is only logged.
     */
    private fun work(label: String, what: String, timeoutMs: Long, start: ((ExecResult) -> Unit) -> Unit, end: (ExecResult) -> Unit) {
        val id = ++workSeq
        working = id; workLabel = label
        ui.showBusy(label)
        val expiry = timer.schedule({ main.execute {
            if (working == id) {
                working = 0; log("$what: no end within $timeoutMs ms")
                lastResult = ExecResult.Failed(TimeoutException("$what did not finish within $timeoutMs ms"))
                ui.showMessage("The app did not confirm that it finished. It may still finish; check before trying again.")
            }
        } }, timeoutMs, TimeUnit.MILLISECONDS)
        start { r -> main.execute {
            if (closed) { log("$what: ended after the bar closed, result dropped ($r)"); expiry.cancel(false); return@execute }
            if (working != id) { log("$what: late end ignored ($r)"); return@execute }
            working = 0; expiry.cancel(false); lastResult = r
            end(r)
        } }
    }

    private fun execute(c: MapResult.Call, confirmed: Boolean) {
        if (closed || rejectWhileWorking(null)) return
        val preview = executor.preview(c)
        val a = registry.action(c.action)!!
        work("Working…", c.action, a.timeoutMs, { onEnd -> BarScope.with(scope) { executor.execute(c, screen(), confirmed, onEnd) } }) { e ->
            when (e) {
                is ExecResult.Done -> ui.showMessage("Done: $preview", e.undo?.let { u -> "Undo" to { undo(u, c.action) } })
                ExecResult.NeedsConfirm -> confirm(c, screen())
                is ExecResult.Blocked -> ui.showMessage("Not available here: ${e.reason}")
                is ExecResult.Failed -> ui.showMessage("Couldn't do that: ${failureMessage(e.error)}")
            }
        }
    }

    private fun undo(u: Undo, action: String) {
        if (closed || rejectWhileWorking(null)) return
        work("Undoing…", "undo $action", u.timeoutMs, { onEnd -> BarScope.with(scope) { u.start(onEnd) } }) { e ->
            if (e is ExecResult.Failed) ui.showMessage("Undo failed: ${failureMessage(e.error)}") else ui.showMessage("Undone")
        }
    }

    companion object {
        /**
         * Default command deadline: 11 s, one second more than the mapper's own default limit (SlmConfig.timeLimitMs,
         * 10 s), so a slow command ends with the mapper's message and its result instead of being cut by the deadline.
         */
        const val DEFAULT_DEADLINE_MS = 11_000L
        /** Guided sessions: 90 s without input per question ([guidedTimeoutMs]). */
        const val DEFAULT_GUIDED_TIMEOUT_MS = 90_000L
    }
}
