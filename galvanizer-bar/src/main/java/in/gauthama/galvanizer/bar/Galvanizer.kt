package `in`.gauthama.galvanizer.bar

import android.app.Activity
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.savedstate.SavedStateRegistryOwner
import java.lang.ref.WeakReference

/**
 * One-call entry point: `Galvanizer.attach(activity)` after setContent / setContentView.
 * Adds a full-size, touch-transparent overlay as the last child of android.R.id.content, so it sits above
 * Compose or View content alike. Prototype: no model, the preview card is fake.
 *
 * Obstacles (bottom bars, the host's own FAB, a bottom input row): `Galvanizer.avoid(view)` for Views,
 * `Modifier.galvanizerAvoid()` for composables. The collapsed button is kept clear of them.
 */
object Galvanizer {
    /**
     * @param end default side when nothing is saved: bottom-end (true) or bottom-start.
     * @param bottomOffsetDp a full-width band at the bottom treated as an obstacle (older integrations; prefer avoid()).
     * @param screenId key for the remembered button position; default: the activity class name.
     */
    data class Options(val end: Boolean = true, val bottomOffsetDp: Int = 0, val screenId: String? = null)

    private const val KEY = "galvanizer.commandbar"

    @JvmStatic
    @JvmOverloads
    fun attach(activity: Activity, options: Options = Options()): CommandBarView {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        content.findViewById<CommandBarView>(R.id.galvanizer_bar)?.let { return it }
        val bar = CommandBarView(activity, options, options.screenId ?: activity.javaClass.name)
        (activity as? SavedStateRegistryOwner)?.savedStateRegistry?.let { reg ->
            reg.consumeRestoredStateForKey(KEY)?.let(bar::restore)
            reg.registerSavedStateProvider(KEY) { bar.save() }
        }
        (activity as? androidx.activity.ComponentActivity)?.onBackPressedDispatcher?.addCallback(activity, bar.back)
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        content.addView(bar, lp)
        // Keep the overlay on top if the host adds views later, and re-add it if the host replaces its content
        // (setContentView / Compose setContent remove every child of the content root).
        content.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View, child: View) {
                if (child !== bar) content.post { if (bar.parent === content) bar.bringToFront() }
            }
            override fun onChildViewRemoved(parent: View, child: View) {
                if (child === bar) content.post { if (bar.parent == null) content.addView(bar, lp) }
            }
        })
        return bar
    }

    /**
     * Marks a host View the collapsed button must not cover. Tracked while it is attached and shown (moves, resizes,
     * rotation, scrolling); ignored while detached or hidden; held weakly. close() unregisters it explicitly.
     */
    @JvmStatic
    fun avoid(view: View): AutoCloseable {
        val ref = WeakReference(view)
        val entry = Obstacles.Entry(
            root = { ref.get()?.takeIf { it.isAttachedToWindow }?.rootView },
            rect = {
                ref.get()?.takeIf { it.isAttachedToWindow && it.isShown && it.width > 0 && it.height > 0 }?.let {
                    val p = IntArray(2); it.getLocationInWindow(p); Rect(p[0], p[1], p[0] + it.width, p[1] + it.height)
                }
            },
            alive = { ref.get() != null },
        )
        val layout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> Obstacles.changed() }
        val attach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Obstacles.changed()
            override fun onViewDetachedFromWindow(v: View) = Obstacles.changed()
        }
        view.addOnLayoutChangeListener(layout); view.addOnAttachStateChangeListener(attach)
        Obstacles.add(entry)
        return AutoCloseable {
            Obstacles.remove(entry)
            ref.get()?.let { it.removeOnLayoutChangeListener(layout); it.removeOnAttachStateChangeListener(attach) }
        }
    }
}

/** Registry of host obstacles, main thread only. Bars filter by their own window (root view). */
internal object Obstacles {
    class Entry(val root: () -> View?, val rect: () -> Rect?, val alive: () -> Boolean = { true })

    private val entries = LinkedHashSet<Entry>()
    private val bars = LinkedHashSet<CommandBarView>()

    fun add(e: Entry) { entries += e; changed() }
    fun remove(e: Entry) { if (entries.remove(e)) changed() }
    fun bar(b: CommandBarView, on: Boolean) { if (on) bars += b else bars -= b }
    fun changed() = bars.toList().forEach { it.obstaclesChanged() }

    /** Window-coordinate rects of the obstacles currently on screen in [root]'s window. */
    fun rects(root: View): List<Rect> {
        entries.removeAll { !it.alive() }
        return entries.filter { it.root() === root }.mapNotNull { it.rect() }
    }
}
