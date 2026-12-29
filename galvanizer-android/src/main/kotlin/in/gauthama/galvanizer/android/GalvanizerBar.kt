package `in`.gauthama.galvanizer.android

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.graphics.Typeface
import android.os.Handler
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.os.Looper
import android.util.Log
import android.view.animation.LinearInterpolator
import androidx.core.view.ViewCompat
import `in`.gauthama.galvanizer.bar.BarColors
import `in`.gauthama.galvanizer.bar.CommandBarView
import `in`.gauthama.galvanizer.bar.Galvanizer as Bar
import `in`.gauthama.galvanizer.core.Galvanizer
import `in`.gauthama.galvanizer.core.GuidedState
import `in`.gauthama.galvanizer.core.Severity
import `in`.gauthama.galvanizer.core.Hints
import `in`.gauthama.galvanizer.core.Mapper
import `in`.gauthama.galvanizer.core.NegationGuard
import `in`.gauthama.galvanizer.core.Registry
import `in`.gauthama.galvanizer.slm.SlmMapper
import java.util.concurrent.Executors

/**
 * Attaches the command bar to [activity] and drives it with [registry] + [mapper]:
 * ```
 * val mapper = SlmMapper(SlmConfig(modelPath)).also { it.bindToProcess() }
 * GalvanizerBar.attach(this, registry, mapper) { currentScreenId }
 * ```
 */
object GalvanizerBar {
    /** The input's hint while a question waits for its answer. */
    const val ASK_HINT = "Reply what is asked for"
    /** The card after speech with voiceReview on: the heard text is in the field. */
    const val VOICE_REVIEW = "Check the words, then press Send"
    private const val TAG = "Galvanizer"

    /**
     * The step log attach uses: [log] in a debuggable build or with [logInRelease], else nothing. The setup lines
     * (check findings, which recognizer) hold no user text and are always written.
     */
    internal fun stepLog(log: ((String) -> Unit)?, debuggable: Boolean, logInRelease: Boolean): (String) -> Unit =
        log?.takeIf { debuggable || logInRelease } ?: {}

    /**
     * [hints]: the rotating hint (null when [HintOptions.rotate] is off; set `enabled = false` to stop it at run time).
     * [help]: the help control in the bar (null when [HintOptions.help] is off).
     */
    class Handle(val bar: CommandBarView, val controller: CommandController, val voice: VoiceController,
                 val hints: HintRotator? = null, val help: View? = null)

    fun attach(
        activity: Activity, registry: Registry, mapper: Mapper, options: Bar.Options = Bar.Options(),
        deadlineMs: Long = CommandController.DEFAULT_DEADLINE_MS, pendingTimeoutMs: Long = 30_000,
        guard: NegationGuard = NegationGuard(), confirmEveryCall: Boolean = false, hints: HintOptions = HintOptions(),
        /** Speech language, BCP 47 ("en-IN"), for the on-device recognizer and the phone's speech service; null: their default. */
        voiceLanguage: String? = null,
        /**
         * Off by default. On: when the phone's speech service has no offline model for the language, voice tries again
         * online (the audio may go to the service's servers). Has no effect on the on-device recognizer.
         */
        voiceOnlineFallback: Boolean = false,
        /** Voice: the heard text waits in the field (keyboard open) for Send, like typed text; off: it is sent at once. */
        voiceReview: Boolean = false,
        /** Guided sessions: time without any input before the session is cancelled. */
        guidedTimeoutMs: Long = CommandController.DEFAULT_GUIDED_TIMEOUT_MS,
        /** The screen showing now; 0.9.0: may be left out when the registry has one screen (e.g. none declared). */
        screen: (() -> String)? = null,
        /**
         * The step log of the bar and of voice. Its lines can hold the user's own words (heard text, a blocked
         * sentence, a dropped result with its values), so it is written in debuggable builds only, unless
         * [logInRelease] is true. Default: Logcat, tag Galvanizer. null: no step log at all.
         */
        log: ((String) -> Unit)? = { Log.i(TAG, it) },
        /** Also write [log] in release builds. Off by default: the user's words must not reach the system log. */
        logInRelease: Boolean = false,
    ): Handle {
        val screen: () -> String = screen ?: registry.screens.singleOrNull()?.let { only -> { only } }
            ?: throw IllegalArgumentException("the registry has screens ${registry.screens.joinToString()}: pass screen = { ... }")
        val bar = Bar.attach(activity, options)
        wrapInput(bar)
        // Attached again to the same bar: the earlier hint stops and its help control goes, so only this one shows.
        (bar.getTag(R.id.galvanizer_hints) as? Pair<*, *>)?.let { (r, help) ->
            (r as? HintRotator)?.enabled = false; (help as? View)?.let { (it.parent as? ViewGroup)?.removeView(it) }
        }
        val main = Handler(Looper.getMainLooper())
        val ui = BusyBarUi(bar)
        // Setup findings: logged; an ERROR stops a debug build here, so the developer sees it at once (release: logged only).
        val findings = Galvanizer.checkAll(registry, mainThreadHandlers = true)
        findings.forEach { Log.w("Galvanizer", "${it.severity}: ${it.message}") }
        val errors = findings.filter { it.severity == Severity.ERROR }
        val debuggable = activity.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (errors.isNotEmpty() && debuggable)
            throw IllegalStateException("Galvanizer.check: " + errors.joinToString("; ") { it.message })
        val stepLog = stepLog(log, debuggable, logInRelease)
        // Debuggable apps: a missing model file is logged with the adb command, and one Toast per start says so.
        (mapper as? SlmMapper)?.let { ModelFile.checkAtAttach(activity, it.config.modelPath, debuggable) }
        val examples = Hints(registry)
        val daemon = { name: String -> java.util.concurrent.ThreadFactory { r -> Thread(r, name).apply { isDaemon = true } } }
        val background = Executors.newSingleThreadExecutor(daemon("galv-map"))
        val timer = Executors.newSingleThreadScheduledExecutor(daemon("galv-deadline"))
        val c = CommandController(
            registry, mapper, ui, screen,
            main = { r -> main.post(r) },
            background = background,
            timer = timer,
            deadlineMs = deadlineMs,
            pendingTimeoutMs = pendingTimeoutMs,
            log = stepLog,
            guard = guard,
            confirmEveryCall = confirmEveryCall,
            hints = examples.takeIf { hints.tryLine || hints.help },
            tryLine = hints.tryLine,
            guidedTimeoutMs = guidedTimeoutMs,
            debuggable = debuggable,
        )
        keepGuided(activity, c, main)
        bar.input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = c.onInputChanged()
        })
        // Voice: the on-device recognizer, else the phone's speech service (may be online), else the mic stays disabled
        // with a description saying why. The host app declares RECORD_AUDIO; the permission is asked on the first tap.
        val choice = chooseVoice(activity, voiceLanguage, voiceOnlineFallback)
        Log.i("Galvanizer", "voice: ${if (choice.speech == null) "off, " else ""}${choice.description}")
        val v = VoiceController(choice.speech, choice.description, object : VoiceHost {
            override fun hasPermission() = hasMicPermission(activity)
            override fun requestPermission(onResult: (Boolean) -> Unit) = requestMicPermission(activity, onResult)
            override fun setMic(enabled: Boolean, description: String, listening: Boolean, onTap: (() -> Unit)?) =
                bar.setMic(enabled, description, listening, onTap)
            // Spoken words wrap to 2 lines like a typed command: the Listening card has only Stop, set after the card (any other card clears it).
            override fun showListening(onStop: () -> Unit) { c.showListening(onStop); bar.input.setTag(R.id.galvanizer_free_answer, true) }
            override fun showMessage(message: String) = c.showVoiceMessage(message)
            override fun setText(text: String) { bar.input.setText(text); bar.input.setSelection(bar.input.text.length) } // the latest words stay in view
            override fun alternatives() = c.voiceAlternatives()
            override fun choose(texts: List<String>) = c.chooseVoice(texts)
            override fun send(text: String) {
                // a guided answer is always reviewed first (names, notes: speech is weak on them)
                if (voiceReview || c.guidedStep != null) { c.showVoiceMessage(VOICE_REVIEW); bar.setInput(text) } // the user edits or sends
                else { bar.input.setText(text); bar.input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEND) }
            }
        }, log = stepLog)
        val rotation = if (hints.rotate) hintRotator(bar, ui, main, hints.intervalMs) {
            examples.examples(runCatching { registry.available(screen()) }.getOrDefault(emptyList()))
        } else null
        val rotator = rotation?.first
        // TalkBack: one fixed description (the first example of the screen at attach), not updated when the hint changes, so it is not re-read.
        val first = runCatching { examples.examples(registry.available(screen())) }.getOrDefault(emptyList()).firstOrNull()
            ?: examples.order.firstOrNull()?.second
        bar.input.contentDescription = first?.takeIf { hints.rotate || hints.help }?.let { "Type a command, for example $it" }
        val help = if (hints.help) helpButton(bar) { c.showHelp() } else null
        ui.onBusy = { label -> v.setBusy(label); if (label != null) rotation?.second?.invoke(); rotator?.busy = label != null; help?.isEnabled = label == null }
        (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            // no timer after destroy; 0.8.1: the controller closes here, before the activity's own onDestroy (where the
            // host closes the model), so no queued command or state callback uses the closed model
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                v.release(); rotator?.enabled = false
                c.close() // the executors stay: a running handler may still need the timer
            }
        })
        bar.listener = object : CommandBarView.Listener {
            override fun onExpanded() = c.onExpanded()
            override fun onCollapsed() { v.onCollapsed(); c.onCollapsed() }
            override fun onSubmit(text: String) = c.submit(text)
        }
        c.onScreenChange = { rotator?.refresh() }
        // A question waits for its answer: this hint instead of examples (also with the rotating hint off).
        val idle = ui.idleHint
        c.onPendingChange = { asking ->
            if (rotator != null) rotator.asking = asking
            else { ui.idleHint = if (asking) ASK_HINT else idle; if (!ui.busy) bar.input.hint = ui.idleHint }
        }
        rotator?.refresh()
        // The bar removed from the window: the rotating hint stops (no timer keeping the activity); back again: it resumes.
        if (rotator != null) bar.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            private var resume = false
            override fun onViewDetachedFromWindow(view: View) { resume = rotator.enabled; rotator.enabled = false }
            override fun onViewAttachedToWindow(view: View) { if (resume) { resume = false; rotator.enabled = true } }
        })
        bar.setTag(R.id.galvanizer_hints, rotator to help)
        return Handle(bar, c, v, rotator, help)
    }

    /** Sessions kept across rotation (in memory: a process death loses them, and the restored mark says so). */
    private val keptGuided = HashMap<String, Pair<GuidedState, String>>()
    private const val GUIDED_KEY = "in.gauthama.galvanizer.guided"

    /**
     * A guided session survives rotation: when the activity saves its state, the session is kept in memory and a mark
     * goes into the saved state. The new activity's attach resumes it. The mark without a kept session means the
     * process died: the card says the form was closed. Hosts that are not a SavedStateRegistryOwner lose the session.
     */
    private fun keepGuided(activity: Activity, c: CommandController, main: Handler) {
        val reg = (activity as? androidx.savedstate.SavedStateRegistryOwner)?.savedStateRegistry ?: return
        val id = activity.javaClass.name
        val open = runCatching { reg.consumeRestoredStateForKey(GUIDED_KEY)?.getBoolean("open") }.getOrNull() == true
        val kept = keptGuided.remove(id)
        if (open) main.post { if (kept != null) c.resumeGuided(kept.first, kept.second) else c.guidedLost() }
        runCatching { reg.unregisterSavedStateProvider(GUIDED_KEY) }
        runCatching {
            reg.registerSavedStateProvider(GUIDED_KEY) {
                val snap = c.guidedSnapshot()
                if (snap != null) keptGuided[id] = snap else keptGuided.remove(id)
                android.os.Bundle().apply { putBoolean("open", snap != null) }
            }
        }
    }

    /** Lines a typed or dictated command shows before it scrolls inside the field. */
    const val INPUT_LINES = 2

    /**
     * A long command readable before Send: text wraps from one line to [INPUT_LINES], then scrolls inside the field with
     * the cursor kept in view. Empty, the field stays one line, so the hints (rotating, scrolling, the question's hint)
     * look as before. While the card shows buttons (Confirm, Cancel, options) the field stays one line too, so it never
     * pushes them off the screen. The input type stays plain text (no new line): the keyboard keeps its Send key. Once
     * per bar.
     */
    internal fun wrapInput(bar: CommandBarView) {
        val input = bar.input
        if (input.getTag(R.id.galvanizer_input_wrap) != null) return
        input.setTag(R.id.galvanizer_input_wrap, true)
        // The bar docks the input's panel at a fixed height (one line): it grows with the field instead, never below that.
        val panel = input.parent as? View
        panel?.let {
            val lp = it.layoutParams
            if (lp != null && lp.height > 0) { it.minimumHeight = lp.height; lp.height = ViewGroup.LayoutParams.WRAP_CONTENT; it.layoutParams = lp }
            // Centred, not baseline-aligned: a scrolled field's baseline would push the panel taller than its two lines.
            (it as? LinearLayout)?.isBaselineAligned = false
        }
        fun cardButtons(v: View): Boolean = v !== panel && v.isShown &&
            (v is android.widget.Button || (v is ViewGroup && (0 until v.childCount).any { cardButtons(v.getChildAt(it)) }))
        var wrapped: Boolean? = null
        // A TextView is as tall as its hint too, and a line limit does not apply to the hint: a long hint would wrap and
        // make the field tall. A height limit in pixels applies to both, so the field is capped at the height of the
        // text's own lines (one or two); the hint itself is not changed (TalkBack and the busy state read it).
        fun cap() {
            val l = input.layout ?: return
            val n = minOf(l.lineCount, INPUT_LINES)
            val fm = input.paint.fontMetricsInt
            val bottomPad = if (l.lineCount > n && input.includeFontPadding) fm.bottom - fm.descent else 0
            val h = maxOf(input.minHeight, l.getLineTop(n) + bottomPad + input.compoundPaddingTop + input.compoundPaddingBottom)
            if (input.maxHeight != h) input.maxHeight = h
        }
        fun apply() {
            // a guided question without options (free text, a date): only its fixed controls row shows, which the field
            // cannot push away (the card's scrolling part shrinks), so the answer wraps too
            val wrap = !input.text.isNullOrEmpty() && (input.getTag(R.id.galvanizer_free_answer) == true || !cardButtons(bar))
            if (wrap != wrapped) {
                wrapped = wrap
                input.setHorizontallyScrolling(!wrap)
                if (!wrap) input.maxLines = 1
                input.isVerticalScrollBarEnabled = wrap
                if (!wrap) input.scrollTo(0, 0)
            }
            if (wrap) { cap(); input.post { if (input.layout != null) input.bringPointIntoView(maxOf(0, input.selectionEnd)) } }
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = apply()
        })
        // After each layout: a card with buttons shown or gone, and the cap for the text's lines as laid out.
        bar.viewTreeObserver.addOnGlobalLayoutListener { apply() }
        apply()
    }

    /**
     * The rotating hint on the input: rotates while empty, focused or not; stops on typed text and busy; a short fade.
     * A hint wider than the input scrolls through once (after 1 s, at 60 dp/s) and stays at its end for 1 s; then the
     * next hint comes straight in (no scroll back). Only when there is no next hint (one example, or the rotation stopped)
     * does it go back to its start. With animations off: no fade and no scroll.
     * Returns the rotator and a reset for the scroll (busy).
     */
    private fun hintRotator(bar: CommandBarView, ui: BusyBarUi, main: Handler, intervalMs: Long, examples: () -> List<String>): Pair<HintRotator, () -> Unit> {
        val input = bar.input
        val base = input.hint
        val color = input.hintTextColors
        val dpPerSec = 60 * input.resources.displayMetrics.density
        var fade: ValueAnimator? = null
        var scroll: ValueAnimator? = null
        var rot: HintRotator? = null
        fun animate() = ValueAnimator.areAnimatorsEnabled()
        /** Pixels of [text] that do not fit in the input (0 before layout). */
        fun overflow(text: CharSequence): Int {
            val room = input.width - input.totalPaddingLeft - input.totalPaddingRight
            return if (room <= 0) 0 else maxOf(0, kotlin.math.ceil(input.paint.measureText(text.toString()) - room).toInt())
        }
        fun scrollMs(px: Int) = (px / dpPerSec * 1000).toLong()
        fun stopScroll() { scroll?.cancel(); scroll = null; input.scrollTo(0, 0) }
        fun startScroll(text: CharSequence) {
            stopScroll()
            val px = overflow(text)
            if (px == 0 || !animate() || input.text.isNotEmpty() || ui.busy) return
            scroll = ValueAnimator.ofInt(0, px).apply {
                startDelay = 1000; duration = scrollMs(px); interpolator = LinearInterpolator()
                addUpdateListener { a -> if (input.text.isEmpty() && !ui.busy) input.scrollTo(a.animatedValue as Int, 0) else stopScroll() }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        // The next hint replaces this one (and resets the scroll); without one, back to the start.
                        if (!cancelled) main.postDelayed({ if (scroll === this@apply && rot?.running != true) { scroll = null; input.scrollTo(0, 0) } }, 1500)
                    }
                })
                start()
            }
        }
        // On screen: 1 s before the scroll, the scroll, 1 s at the end; then the next hint.
        val need = { text: String -> overflow(text).let { if (it == 0 || !animate()) 0L else 1000 + scrollMs(it) + 1000 } }
        val r = HintRotator(examples, intervalMs, schedule = { ms, f -> val t = Runnable(f); main.postDelayed(t, ms); { main.removeCallbacks(t) } }, showMs = need) { ex ->
            val text = ex ?: if (rot?.asking == true) ASK_HINT else base
            ui.idleHint = text
            if (ui.busy || input.hint == text) return@HintRotator
            stopScroll()
            if (animate() && input.isShown) { // reduced motion (animations off): no fade
                // Fade from clear up to the hint's own alpha (never above it, so it never looks like typed text).
                fade?.cancel()
                val full = Color.alpha(color.defaultColor)
                input.setHintTextColor(color.withAlpha(0))
                input.hint = text
                fade = ValueAnimator.ofInt(0, full).apply {
                    duration = 250
                    addUpdateListener { a -> input.setHintTextColor(color.withAlpha(a.animatedValue as Int)) }
                    addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) = input.setHintTextColor(color) })
                    start()
                }
            } else input.hint = text
            startScroll(text)
        }
        rot = r
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (scroll != null) stopScroll() // typed text: the field scrolls itself again
                r.hasText = !s.isNullOrEmpty()
            }
        })
        // First layout or a new width (bar opened, rotation): scroll the hint shown now if it no longer fits.
        input.addOnLayoutChangeListener { _, l, _, rt, _, ol, _, or, _ ->
            if (rt - l != or - ol && input.text.isEmpty() && !ui.busy) input.post { startScroll(input.hint ?: "") }
        }
        return r to { if (scroll != null) stopScroll() }
    }

    /**
     * "?" at the end of the input panel: 48 dp, described for TalkBack; opens the help list. In the bar's accent colour
     * when that is readable on the panel (4.5:1), otherwise in the panel's text colour (e.g. a dark panel).
     */
    private fun helpButton(bar: CommandBarView, onTap: () -> Unit): View {
        val d = bar.resources.displayMetrics.density
        val c = bar.colors
        val color = if (BarColors.contrast(c.accent, c.surface) >= BarColors.TEXT_CONTRAST) c.accent else c.onSurface
        val b = TextView(bar.context).apply {
            text = "?"; textSize = 20f; setTypeface(typeface, Typeface.BOLD); setTextColor(color); gravity = Gravity.CENTER
            minWidth = (48 * d).toInt(); minHeight = (48 * d).toInt()
            contentDescription = "Example commands"
            val tv = TypedValue(); context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
            if (tv.resourceId != 0) setBackgroundResource(tv.resourceId)
            isClickable = true; isFocusable = true
            setOnClickListener { onTap() }
        }
        (bar.input.parent as ViewGroup).addView(b, LinearLayout.LayoutParams((48 * d).toInt(), (48 * d).toInt()))
        return b
    }
}

/**
 * [BarUi] on the bar's public API. Busy (Getting ready, Thinking, Working): the label on the card (announced by the bar),
 * a spinning mark on the bar button (also while collapsed), the text field disabled with a hint and state that say it is
 * busy, the button described as busy, the mic disabled ([onBusy]). Undo is not on screen while busy (the busy card replaces it) and the controller
 * rejects it. Cancel only when the controller offers one (the model phase). Busy ends with the next other card: the
 * field is enabled again and, after a result, gets the focus back.
 */
internal class BusyBarUi(private val bar: CommandBarView) : BarUi {
    /** The hint when not busy: the bar's own, or the rotating example. */
    var idleHint: CharSequence = bar.input.hint
    private val idleButton = bar.toggle.contentDescription
    private val ring = BusyRing(bar.resources.displayMetrics.density, bar.colors.onAccent)
    var busy = false; private set
    /** Busy label ("Thinking", "Working") or null when busy ends: voice input disables the mic. */
    var onBusy: ((String?) -> Unit)? = null

    override fun showBusy(message: String, onCancel: (() -> Unit)?) {
        bar.input.setTag(R.id.galvanizer_free_answer, null)
        // The bar's busy card has no buttons: with a Cancel, a message card with that one button, the field disabled here.
        if (onCancel == null) bar.showBusy(message) else bar.showMessage(message, "Cancel" to onCancel)
        val label = message.trimEnd('…', '.')
        bar.input.isEnabled = false
        bar.input.hint = "Busy: $label"
        ViewCompat.setStateDescription(bar.input, "busy, $label")
        bar.toggle.contentDescription = "$idleButton, busy: $label"
        if (!busy) { busy = true; bar.toggle.foreground = ring; ring.start() }
        onBusy?.invoke(label)
    }

    private fun idle(focus: Boolean) {
        if (!busy) return
        busy = false
        ring.stop(); bar.toggle.foreground = null
        bar.input.isEnabled = true
        bar.input.hint = idleHint
        ViewCompat.setStateDescription(bar.input, null)
        bar.toggle.contentDescription = idleButton
        onBusy?.invoke(null)
        if (focus && bar.expanded) bar.setInput(bar.input.text.toString()) // public way to focus the field (and keyboard)
    }

    override fun showMessage(message: String, action: Pair<String, () -> Unit>?) { bar.input.setTag(R.id.galvanizer_free_answer, null); bar.showMessage(message, action); idle(true) }
    override fun showConfirm(preview: String, onConfirm: () -> Unit, onCancel: () -> Unit) { bar.input.setTag(R.id.galvanizer_free_answer, null); bar.showConfirm(preview, onConfirm, onCancel); idle(false) }
    override fun showChoices(prompt: String, choices: List<Pair<String, () -> Unit>>) { bar.input.setTag(R.id.galvanizer_free_answer, null); bar.showChoices(prompt, choices); idle(false) }
    override fun showQuestion(question: String, onCancel: () -> Unit) { bar.input.setTag(R.id.galvanizer_free_answer, null); bar.showQuestion(question, onCancel); idle(false) }
    override fun showGuided(question: String, options: List<Pair<String, () -> Unit>>, controls: List<Pair<String, () -> Unit>>, announcement: String?) {
        bar.showChoices(question, options, controls, announcement); idle(false)
        bar.input.setTag(R.id.galvanizer_free_answer, options.isEmpty()) // set after the card: every other card clears it
    }
    override fun showSummary(title: String, lines: List<Pair<String, () -> Unit>>, onConfirm: () -> Unit, onCancel: () -> Unit, announcement: String?) {
        bar.input.setTag(R.id.galvanizer_free_answer, null); bar.showSummary(title, lines, onConfirm, onCancel, announcement); idle(false)
    }
    override fun setInput(text: String) {
        bar.setInput(text)
        if (busy) bar.input.isEnabled = false
    }
    override fun clearCard() { bar.input.setTag(R.id.galvanizer_free_answer, null); bar.clearCard(); idle(true) }
}

/** An arc turning around the inside edge of the bar button, in the colour of the button's icon. */
private class BusyRing(private val density: Float, ringColor: Int) : Drawable(), Animatable {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * density; color = ringColor; strokeCap = Paint.Cap.ROUND }
    private var angle = 0f
    private val oval = RectF()
    private val anim = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 1000; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { angle = it.animatedValue as Float; invalidateSelf() }
    }
    override fun draw(canvas: Canvas) {
        oval.set(bounds); oval.inset(4 * density, 4 * density)
        canvas.drawArc(oval, angle, 100f, false, paint)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun start() = anim.start()
    override fun stop() = anim.cancel()
    override fun isRunning() = anim.isRunning
}
