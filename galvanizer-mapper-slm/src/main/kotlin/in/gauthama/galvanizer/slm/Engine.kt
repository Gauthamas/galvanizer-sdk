package `in`.gauthama.galvanizer.slm

/** Prefill or decode stats of one step. */
data class Step(val tokens: Int, val ms: Double)

/** Thrown by [LlmEngine.prefill] / [LlmEngine.complete] when [LlmEngine.cancel] stopped them. */
class EngineCancelled : Exception("cancelled")

/** One completion: suffix prefill, decode and the raw text. */
data class Completion(val text: String, val prefill: Step, val decode: Step)

/** The model runtime behind [SlmMapper]. [LlamaEngine] on device; a fake in the JVM tests. Not thread-safe: SlmMapper locks. */
interface LlmEngine {
    val loaded: Boolean
    /** The model file's prompt format tag (GGUF general.description), null if it has none. Read before [load]. */
    fun formatTag(modelPath: String): String? = Gguf.string(modelPath)
    /** Loads the base model. Throws if it cannot. */
    fun load(modelPath: String, threads: Int, nCtx: Int)
    /** Attaches the adapter (null detaches). Drops any cached prefix. Throws if it cannot. */
    fun setAdapter(path: String?)
    /** Resets the KV cache and prefills [prefix]; the grammar is used by following [complete] calls. */
    fun prefill(prefix: String, grammar: String): Step
    /** Keeps the prefilled prefix, processes [suffix] and decodes up to [maxTokens] greedily under the grammar. */
    fun complete(suffix: String, maxTokens: Int): Completion
    /** Any thread: stops a running [prefill] / [complete], which then throw [EngineCancelled]. No effect when idle. */
    fun cancel()
    fun release()
}

internal object LlamaNative {
    init { System.loadLibrary("galvslm") }
    external fun load(path: String, threads: Int, nCtx: Int): Long
    external fun setAdapter(h: Long, path: String?): String
    external fun setPrefix(h: Long, prefix: String, grammar: String): String
    external fun run(h: Long, suffix: String, maxTokens: Int): String
    external fun cancel(h: Long)
    external fun free(h: Long)
}

/** llama.cpp through the module's JNI bridge (src/main/cpp/galv_slm.cpp). */
class LlamaEngine : LlmEngine {
    @Volatile private var h = 0L
    override val loaded get() = h != 0L

    override fun load(modelPath: String, threads: Int, nCtx: Int) {
        release()
        h = LlamaNative.load(modelPath, threads, nCtx)
        check(h != 0L) { "llama.cpp could not load $modelPath" }
    }

    override fun setAdapter(path: String?) {
        val e = LlamaNative.setAdapter(h, path)
        check(e.isEmpty()) { "$e: $path" }
    }

    override fun prefill(prefix: String, grammar: String): Step {
        val r = LlamaNative.setPrefix(h, prefix, grammar)
        if (r == "aborted") throw EngineCancelled()
        check(!r.startsWith("error")) { r }
        val (t, ms) = r.split(',')
        return Step(t.toInt(), ms.toDouble())
    }

    override fun complete(suffix: String, maxTokens: Int): Completion {
        val r = LlamaNative.run(h, suffix, maxTokens)
        if (r == "aborted") throw EngineCancelled()
        check(!r.startsWith("error")) { r }
        val (head, out) = r.split('\n', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val (pt, pms, gt, gms) = head.split(',')
        return Completion(out, Step(pt.toInt(), pms.toDouble()), Step(gt.toInt(), gms.toDouble()))
    }

    override fun cancel() { val x = h; if (x != 0L) LlamaNative.cancel(x) }

    override fun release() { if (h != 0L) LlamaNative.free(h); h = 0L }
}
