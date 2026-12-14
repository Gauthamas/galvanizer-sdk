package `in`.gauthama.galvanizer.slm

import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import `in`.gauthama.galvanizer.core.ActionSpec
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.Mapper
import java.io.Closeable
import java.time.LocalDate
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * @param modelPath shared base GGUF (outside the APK and the repo; swap with [SlmMapper.configure]).
 * @param adapterPath optional per-app LoRA GGUF attached to the base.
 * @param idleReleaseMs release the model after this long without a call (0 = never).
 * @param prefixCache keep the prompt prefix of the current screen in the KV cache (off only to measure its effect).
 * @param debug log load / prefill / decode times.
 * @param warmPrefix build the prompt prefix of the current screen before the first command ([prepare] with actions)
 *   and again after a screen change ([warm]); off only to measure its effect.
 * @param warmDelayMs pause after [warm] is asked before it runs; a newer [warm] in that time replaces it.
 * @param timeLimitMs hard limit per command (prefill + decode, not the model load); past it the native run is cancelled
 *   and [map] returns Unsure(no candidates, [timeLimitMessage]). Default 10 s. 0 = no limit.
 */
data class SlmConfig(
    val modelPath: String,
    val adapterPath: String? = null,
    val threads: Int = 4,
    val nCtx: Int = 2048,
    val maxTokens: Int = 48,
    val askQuestion: String = "Please say the whole command",
    val idleReleaseMs: Long = 120_000,
    val prefixCache: Boolean = true,
    val debug: Boolean = false,
    val timeLimitMs: Long = 10_000,
    val warmPrefix: Boolean = true,
    val warmDelayMs: Long = 300,
    val timeLimitMessage: String = "Took too long, try again",
)

sealed interface SlmState {
    object Idle : SlmState { override fun toString() = "Idle" }
    /** Loading the model: the bar shows "getting ready". */
    object GettingReady : SlmState { override fun toString() = "GettingReady" }
    object Ready : SlmState { override fun toString() = "Ready" }
    data class Failed(val error: Throwable) : SlmState
}

/** A closed [SlmMapper] was asked to load or run: it refuses instead of loading the model again. */
class SlmClosedException : IllegalStateException("model closed")

/** Times of the last [SlmMapper.map]: [load] only if it loaded the model, [prefix] only on a prefix cache miss. */
data class SlmTiming(val load: Double?, val prefix: Step?, val suffix: Step, val decode: Step, val totalMs: Double, val raw: String)

/**
 * galvanizer-core Mapper on a small language model: prompt from the available actions (Prompt), greedy decode under a
 * grammar, OutputParser -> Call / None / Ask. The core Validator checks the values afterwards. The prompt and the parser
 * follow the model file's format tag ([PromptFormat], read when the model loads); an unknown tag fails the load.
 * Lifecycle: [prepare] on first expand (state GettingReady -> Ready, after the model is loaded and, given the screen's
 * actions, the prompt prefix is in the cache), [warm] after a screen change (rebuilds the prefix in the background while
 * nothing else runs), [release] on background ([bindToProcess]) or after [SlmConfig.idleReleaseMs]. [map] loads on its
 * own if needed. A failed load or run gives None and state Failed.
 */
class SlmMapper(
    config: SlmConfig,
    private val engine: LlmEngine = LlamaEngine(),
    private val log: (String) -> Unit = { Log.i("GalvSlm", it) },
) : Mapper, Closeable {
    @Volatile var config: SlmConfig = config; private set
    @Volatile var state: SlmState = SlmState.Idle; private set
    /** Called on the thread that changed the state. */
    @Volatile var onState: ((SlmState) -> Unit)? = null
    @Volatile var lastTiming: SlmTiming? = null; private set
    /** Prompt format of the loaded model (from its file's tag); null while no model is loaded. Picks prompt and parser. */
    @Volatile var format: PromptFormat? = null; private set

    /** After [close]: [map] gives None with state Failed([SlmClosedException]); prepare and warm do nothing. */
    @Volatile var isClosed = false; private set

    private val lock = ReentrantLock()
    private val worker = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "galv-slm").apply { isDaemon = true } }.apply {
        // close(): a queued release still runs; a delayed warm-up or idle release does not
        executeExistingDelayedTasksAfterShutdownPolicy = false
    }
    /** A release is queued behind a running warm-up or command: a warm-up stops (or does not start); see [release]. */
    @Volatile private var releaseRequested = false
    /** True while [prepare] or [warm] prefills the prompt prefix (the long step a release may cancel). */
    @Volatile private var warming = false
    private var idle: ScheduledFuture<*>? = null
    private var cachedPrefix: String? = null
    private var pendingLoadMs: Double? = null
    /** Only the latest [warm] runs. */
    private val warmGen = java.util.concurrent.atomic.AtomicLong()
    /** True when the prompt prefix of [actions] is in the cache (for tests and timing runs). */
    fun isWarm(actions: List<ActionSpec>): Boolean = lock.withLock {
        val f = format
        engine.loaded && f != null && cachedPrefix == Prompt.prefix(actions, f)
    }

    private fun set(s: SlmState) { state = s; onState?.invoke(s) }
    private fun debug(msg: () -> String) { if (config.debug) log(msg()) }

    /** Swap the model or adapter. A new model path releases the model (next use loads it); a new adapter is re-attached. */
    fun configure(new: SlmConfig) = lock.withLock {
        val old = config; config = new
        if (!engine.loaded) return@withLock
        if (old.modelPath != new.modelPath || old.threads != new.threads || old.nCtx != new.nCtx) releaseLocked()
        else if (old.adapterPath != new.adapterPath) runCatching { engine.setAdapter(new.adapterPath); cachedPrefix = null }
            .onFailure { releaseLocked(); set(SlmState.Failed(it)) }
    }

    /**
     * Load in the background (call on first expand). With [actions] (the current screen's), the prompt prefix is built too
     * and Ready is reported only after that, so the first command does not pay for it. Already Ready: [warm] instead.
     */
    fun prepare(actions: List<ActionSpec> = emptyList()) {
        if (isClosed) { log("prepare after close: refused"); set(SlmState.Failed(SlmClosedException())); return }
        if (state == SlmState.Ready) { warm(actions); return }
        if (state == SlmState.GettingReady) return
        set(SlmState.GettingReady)
        worker.execute {
            lock.withLock {
                runCatching {
                    ensureLoaded(ready = false)
                    if (config.warmPrefix && config.prefixCache && actions.isNotEmpty() && !releaseRequested) warmLocked(actions, "prepare")
                    set(SlmState.Ready)
                }.onFailure {
                    cachedPrefix = null
                    // cancelled by a release: the queued release sets Idle; not a failure
                    if (it is EngineCancelled && releaseRequested) debug { "warm-up cancelled (prepare)" } else set(SlmState.Failed(it))
                }
            }
            scheduleIdle()
        }
    }

    /**
     * Rebuilds the prompt prefix for [actions] in the background (call after a screen change), after
     * [SlmConfig.warmDelayMs]; only when the model is loaded, and only the latest call. A command that arrives meanwhile
     * waits for it (it needs the same prefix) or, for another screen, rebuilds its own.
     */
    fun warm(actions: List<ActionSpec>) {
        val c = config
        if (isClosed || !c.warmPrefix || !c.prefixCache || actions.isEmpty() || !engine.loaded) return
        val gen = warmGen.incrementAndGet()
        worker.schedule({
            if (warmGen.get() != gen) return@schedule
            lock.withLock {
                val f = format
                if (warmGen.get() != gen || releaseRequested || !engine.loaded || f == null || cachedPrefix == Prompt.prefix(actions, f)) return@withLock
                runCatching { warmLocked(actions, "warm") }.onFailure { cachedPrefix = null; debug { "warm failed: $it" } }
            }
        }, c.warmDelayMs, TimeUnit.MILLISECONDS)
    }

    private fun warmLocked(actions: List<ActionSpec>, why: String) {
        warming = true
        try { prefillLocked(actions, why) } finally { warming = false }
    }

    private fun prefillLocked(actions: List<ActionSpec>, why: String) {
        val prefix = Prompt.prefix(actions, format!!)
        if (prefix == cachedPrefix) return
        cachedPrefix = null
        val pre = engine.prefill(prefix, Prompt.grammar(actions))
        cachedPrefix = prefix
        debug { "prefix prefill ${pre.tokens} tok ${"%.1f".format(pre.ms)} ms ($why)" }
    }

    override fun map(sentence: String, actions: List<ActionSpec>, today: LocalDate): MapResult {
        if (actions.isEmpty()) return MapResult.None
        val r = lock.withLock {
            try {
                ensureLoaded()
                val t0 = System.nanoTime()
                val limit = config.timeLimitMs
                val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
                val watchdog = if (limit > 0) worker.schedule({ timedOut.set(true); debug { "time limit ${limit} ms: cancel" }; engine.cancel() }, limit, TimeUnit.MILLISECONDS) else null
                try {
                val fmt = format!!
                val prefix = Prompt.prefix(actions, fmt)
                var pre: Step? = null
                if (!config.prefixCache || prefix != cachedPrefix) {
                    cachedPrefix = null
                    pre = engine.prefill(prefix, Prompt.grammar(actions))
                    cachedPrefix = prefix
                    debug { "prefix prefill ${pre.tokens} tok ${"%.1f".format(pre.ms)} ms (cache miss)" }
                }
                if (timedOut.get()) throw EngineCancelled() // a cancel between prefill and decode
                val c = engine.complete(Prompt.suffix(sentence, today), config.maxTokens)
                if (timedOut.get()) throw EngineCancelled()
                if (!config.prefixCache) cachedPrefix = null
                val total = (System.nanoTime() - t0) / 1e6
                lastTiming = SlmTiming(pendingLoadMs, pre, c.prefill, c.decode, total, c.text).also { pendingLoadMs = null }
                debug { "suffix ${c.prefill.tokens} tok ${"%.1f".format(c.prefill.ms)} ms, decode ${c.decode.tokens} tok ${"%.1f".format(c.decode.ms)} ms, total ${"%.1f".format(total)} ms: \"${c.text}\"" }
                OutputParser.parse(c.text, actions, config.askQuestion, fmt)
                } catch (e: EngineCancelled) {
                    cachedPrefix = null // a cancelled prefill leaves no usable prefix
                    debug { "cancelled after ${"%.0f".format((System.nanoTime() - t0) / 1e6)} ms" }
                    MapResult.Unsure(emptyList(), config.timeLimitMessage)
                } finally { watchdog?.cancel(false) }
            } catch (e: Exception) {
                log("map failed: $e"); cachedPrefix = null; set(SlmState.Failed(e)); MapResult.None
            }
        }
        scheduleIdle()
        return r
    }

    /**
     * Releases the model. Never waits for the model: if a warm-up or a command holds it, a running warm-up is cancelled
     * and the release runs on the mapper's own thread as soon as the model is free (a running command finishes first).
     * Safe on the main thread.
     */
    fun release() {
        if (lock.tryLock()) { try { releaseLocked() } finally { lock.unlock() }; return }
        releaseRequested = true
        if (warming) { debug { "release: cancel the warm-up" }; engine.cancel() }
        try {
            worker.execute { lock.withLock { releaseLocked(); releaseRequested = false } }
        } catch (e: RejectedExecutionException) {
            log("release after close: the release queued by close() frees the model")
        }
    }

    /**
     * Releases the model for good: a later [map] or [prepare] refuses with [SlmClosedException] instead of loading.
     * Like [release], it never waits for a running warm-up or command.
     */
    override fun close() { isClosed = true; release(); worker.shutdown() }

    /** Releases the model when the whole app goes to the background. Call once, on the main thread. */
    fun bindToProcess() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) { debug { "app in background: release" }; release() }
        })
    }

    private fun ensureLoaded(ready: Boolean = true) {
        if (isClosed) throw SlmClosedException()
        if (engine.loaded) return
        if (state != SlmState.GettingReady) set(SlmState.GettingReady)
        val c = config
        val t0 = System.nanoTime()
        try {
            val f = PromptFormat.of(engine.formatTag(c.modelPath), c.modelPath) // before load: an unknown format fails clearly
            engine.load(c.modelPath, c.threads, c.nCtx)
            format = f
            if (c.adapterPath != null) engine.setAdapter(c.adapterPath)
        } catch (e: Exception) { engine.release(); format = null; throw e }
        cachedPrefix = null
        pendingLoadMs = (System.nanoTime() - t0) / 1e6
        debug { "load ${"%.1f".format(pendingLoadMs)} ms (model ${c.modelPath}, ${format?.tag}, adapter ${c.adapterPath ?: "none"})" }
        if (ready) set(SlmState.Ready)
    }

    private fun releaseLocked() {
        idle?.cancel(false); idle = null
        if (engine.loaded) { engine.release(); debug { "released" } }
        cachedPrefix = null; format = null
        if (state != SlmState.Idle) set(SlmState.Idle)
    }

    private fun scheduleIdle() {
        val ms = config.idleReleaseMs
        if (isClosed) return
        lock.withLock {
            idle?.cancel(false)
            idle = if (ms > 0 && engine.loaded) worker.schedule({ debug { "idle: release" }; release() }, ms, TimeUnit.MILLISECONDS) else null
        }
    }
}
