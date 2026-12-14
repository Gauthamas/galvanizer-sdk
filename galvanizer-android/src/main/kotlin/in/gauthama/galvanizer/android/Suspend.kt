package `in`.gauthama.galvanizer.android

import `in`.gauthama.galvanizer.core.ActionBuilder
import `in`.gauthama.galvanizer.core.Completion
import `in`.gauthama.galvanizer.core.Handled
import `in`.gauthama.galvanizer.core.Values
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import `in`.gauthama.galvanizer.core.RegistryBuilder

/**
 * Suspend form of `handlerAsync`: `handlerSuspend(lifecycleScope) { v -> withContext(Dispatchers.IO) { dao.insert(...) } }`.
 * The block starts at once on the calling (main) thread, like every handler, and runs in [scope]. Done when it returns,
 * Failed when it throws or the coroutine is cancelled (also when [scope] is already cancelled). The action's timeout ends
 * the command as Failed but does not cancel the coroutine.
 */
@Suppress("UNCHECKED_CAST")
fun <R> ActionBuilder.handlerSuspend(scope: CoroutineScope, block: suspend (Values) -> R): Handled<R> =
    handlerAsync { v, done -> scope.launchReporting(done) { block(v) } } as Handled<R>

/** Suspend form of `inverseAsync`; same contract as [handlerSuspend]. */
fun ActionBuilder.inverseSuspend(scope: CoroutineScope, block: suspend (Values) -> Unit) =
    inverseAsync { v, done -> scope.launchReporting(done) { block(v) } }

/** 0.9.0: suspend inverse that receives its handler's result (`handlerSuspend { v -> id }.inverseSuspend(scope) { _, id -> }`). */
fun <R> Handled<R>.inverseSuspend(scope: CoroutineScope, block: suspend (Values, R) -> Unit) =
    inverseAsync { v, r, done -> scope.launchReporting(done) { block(v, r) } }

/** 0.9.0: the same in the bar's scope. */
fun <R> Handled<R>.inverseSuspend(block: suspend (Values, R) -> Unit) =
    inverseAsync { v, r, done -> barScope().launchReporting(done) { block(v, r) } }

/**
 * 0.9.0: suspend handler in the bar's own scope ([CommandController.scope]), started on the main thread. A handler that has
 * started runs to its end even if the bar closes (rotation, Back, destroy): only its result is dropped and no card is
 * shown. The bar's timeout still applies. Its return value goes to the inverse chained to the returned [Handled]. Outside
 * the Android bar (e.g. a core Executor in a unit test) it fails with a clear message; pass a scope there.
 */
@Suppress("UNCHECKED_CAST")
fun <R> ActionBuilder.handlerSuspend(block: suspend (Values) -> R): Handled<R> =
    handlerAsync { v, done -> barScope().launchReporting(done) { block(v) } } as Handled<R>

/** 0.9.0: suspend inverse in the bar's own scope; same contract as `handlerSuspend { }`. */
fun ActionBuilder.inverseSuspend(block: suspend (Values) -> Unit) =
    inverseAsync { v, done -> barScope().launchReporting(done) { block(v) } }

/** The scope of the controller that is starting app work on this thread (set only while it starts a handler or an inverse). */
internal object BarScope {
    val current = ThreadLocal<CoroutineScope?>()
    inline fun <T> with(scope: CoroutineScope, block: () -> T): T {
        val old = current.get(); current.set(scope)
        try { return block() } finally { current.set(old) }
    }
}

private fun barScope(): CoroutineScope = BarScope.current.get()
    ?: throw IllegalStateException("handlerSuspend { } without a scope runs only in the Android bar; pass a scope: handlerSuspend(scope) { }")

/**
 * 0.9.0: the current items of [kind] from a [flow] (e.g. a Room query): the bar collects it from attach until it closes, so
 * a change shows at the next command. Before the first value the list is empty.
 */
fun RegistryBuilder.items(kind: String, flow: Flow<List<String>>) = items(kind, FlowItems(flow))

/** Items read from a flow; [start]ed by the controller in its scope. */
internal class FlowItems(private val flow: Flow<List<String>>) : () -> List<String> {
    @Volatile private var latest: List<String> = emptyList()
    private var job: Job? = null
    override fun invoke(): List<String> = latest
    /** Collects in [scope] unless already collecting (in a scope still alive). */
    @Synchronized fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch { flow.collect { latest = it } }
    }
}

private fun CoroutineScope.launchReporting(done: Completion, block: suspend () -> Any?) {
    // The error is caught here so it does not also reach the scope's uncaught-exception handler (an app crash on
    // Android). Cancellation is rethrown. Completion keeps the first report only.
    launch(start = CoroutineStart.UNDISPATCHED) {
        // UNDISPATCHED starts even in a cancelled scope: ensureActive first.
        try { ensureActive(); done.ok(block()) } catch (e: Throwable) { done.fail(e); if (e is CancellationException) throw e }
    }.invokeOnCompletion { cause -> if (cause != null) done.fail(cause) } // e.g. the scope was already cancelled
}
