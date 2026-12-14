package `in`.gauthama.galvanizer.android

/**
 * Hints in the bar, from the actions' examples (core `examples(...)`). Each part can be turned off; [OFF] turns off all.
 * @param rotate the empty input (focused or not) shows one example at a time as its hint, changing every [intervalMs].
 * @param help a help control in the bar that lists the screen's actions with their examples.
 * @param tryLine a "Try: ..." line under "No matching action" and other no-result messages.
 */
data class HintOptions(
    val rotate: Boolean = true,
    val intervalMs: Long = 4_000,
    val help: Boolean = true,
    val tryLine: Boolean = true,
) {
    init { require(intervalMs >= 1_000) { "intervalMs must be at least 1000" } }
    companion object { val OFF = HintOptions(rotate = false, help = false, tryLine = false) }
}

/**
 * The rotating hint, without Android: [examples] gives the current screen's examples in the session's order, [schedule]
 * runs a block after a delay and returns a cancel, [show] sets the hint (null: the bar's own hint). Main thread only.
 *
 * It moves to the next example every [intervalMs] only while it is [enabled], the input has no text ([hasText]) and the
 * bar is not [busy]; focus does not matter. Otherwise the hint stays as it is. Order: the session's order, from the start
 * again after the last.
 */
class HintRotator(
    private val examples: () -> List<String>,
    val intervalMs: Long,
    private val schedule: (Long, () -> Unit) -> () -> Unit,
    /** How long [String] needs on screen (e.g. to scroll a long hint through); the next change waits at least that. */
    private val showMs: (String) -> Long = { 0L },
    private val show: (String?) -> Unit,
) {
    private var index = 0
    private var cancel: (() -> Unit)? = null

    var enabled = true; set(v) { field = v; refresh() }
    var hasText = false; set(v) { field = v; update() }
    var busy = false; set(v) { field = v; update() }
    /** A question waits for its answer: no example in the hint (the bar's own hint) and no rotation. */
    var asking = false; set(v) { if (field != v) { field = v; refresh() } }

    /** The example the hint shows now, or null (disabled, [asking], or no examples on this screen). */
    val current: String? get() = if (!enabled || asking) null else examples().let { if (it.isEmpty()) null else it[index % it.size] }
    /** True while the next change is scheduled. */
    val running: Boolean get() = cancel != null

    /** Shows [current] again (after a screen change or [enabled]) and starts or stops the timer. */
    fun refresh() { show(current); update() }

    private fun update() {
        val go = enabled && !asking && !hasText && !busy && examples().size > 1
        if (go && cancel == null) cancel = schedule(maxOf(intervalMs, current?.let(showMs) ?: 0L)) { cancel = null; index++; show(current); update() }
        else if (!go) { cancel?.invoke(); cancel = null }
    }
}
