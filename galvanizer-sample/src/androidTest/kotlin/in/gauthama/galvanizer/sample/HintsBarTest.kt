package `in`.gauthama.galvanizer.sample

import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.gauthama.galvanizer.android.GalvanizerBar
import `in`.gauthama.galvanizer.android.HintOptions
import `in`.gauthama.galvanizer.core.ActionSpec
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.Mapper
import `in`.gauthama.galvanizer.core.galvanizer
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.Collections

/**
 * The hint parts of GalvanizerBar on the device: attaching twice, detach and destroy, and what the rotating and
 * scrolling hint sends to accessibility. Re-attaches the bar of PlantsActivity to its own registry and a mapper that
 * never runs the model. Every check is logged (tag GalvHints) and asserted at the end.
 */
@RunWith(AndroidJUnit4::class)
class HintsBarTest {
    private lateinit var sc: ActivityScenario<PlantsActivity>
    private val fails = ArrayList<String>()
    private val long = "remove the basil plant from the list on the kitchen window sill"
    private val registry = galvanizer {
        screens("main")
        action("add_plant", "Add a plant") { text("name"); examples("add a rose", long); handler {} }
        action("water_plant", "Water a plant") { text("name"); examples("water fern"); handler {} }
    }
    private val mapper = object : Mapper {
        override fun map(sentence: String, actions: List<ActionSpec>, today: LocalDate): MapResult = MapResult.None
    }
    private val fast = HintOptions(intervalMs = 1000)

    private fun <T> ui(f: (PlantsActivity) -> T): T { var r: Any? = null; sc.onActivity { r = f(it) }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun attach(): GalvanizerBar.Handle = ui { a -> GalvanizerBar.attach(a, registry, mapper, hints = fast) { "main" } }
    private fun check(step: String, got: Any?, ok: Boolean) {
        val line = "| $step | $got | ${if (ok) "pass" else "FAIL"} |"
        Log.i("GalvHints", line); if (!ok) fails += line
    }
    private fun helps(h: GalvanizerBar.Handle): Int = ui { _ ->
        fun count(v: View): Int = (if (v.contentDescription == "Example commands") 1 else 0) +
            if (v is ViewGroup) (0 until v.childCount).sumOf { count(v.getChildAt(it)) } else 0
        count(h.bar)
    }
    private fun until(ms: Long = 5000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(50) }
        return cond()
    }

    private var closed = false
    @After fun close() { if (::sc.isInitialized && !closed) sc.close() }

    @Test fun hintsOnTheBar() {
        sc = ActivityScenario.launch(PlantsActivity::class.java)

        // (a) attaching twice on the same bar: one rotator running, one help control
        val first = attach()
        val second = attach()
        check("attach twice: one help control", helps(second), helps(second) == 1)
        check("attach twice: the first rotator stopped", "first running=${ui { first.hints!!.running }} enabled=${ui { first.hints!!.enabled }}",
            ui { !first.hints!!.running && !first.hints!!.enabled })
        check("attach twice: the second rotator runs", ui { second.hints!!.running }, ui { second.hints!!.running })
        check("attach twice: same bar", first.bar === second.bar, first.bar === second.bar)

        // (c) accessibility while the hint rotates and scrolls: no announcement, no live region, one fixed description
        val events = Collections.synchronizedList(ArrayList<String>())
        val auto = InstrumentationRegistry.getInstrumentation().uiAutomation
        auto.setOnAccessibilityEventListener { e ->
            if (e.packageName == "in.gauthama.galvanizer.sample")
                events += "${AccessibilityEvent.eventTypeToString(e.eventType)} ${e.className} live=${e.contentChangeTypes} text=${e.text}"
        }
        ui { second.bar.expand() }
        Thread.sleep(1000) // the bar's own "Command bar expanded" announcement comes from expand(), not from the hint
        val atExpand = synchronized(events) { events.filter { it.startsWith("TYPE_ANNOUNCEMENT") }.also { events.clear() } }
        check("a11y: announcements from expand (not the hint, not counted)", atExpand, true)
        val desc0 = ui { second.bar.input.contentDescription?.toString() }
        val hints = LinkedHashSet<String>(); val descs = LinkedHashSet<String?>(); var maxScroll = 0
        val end = System.currentTimeMillis() + 14_000
        while (System.currentTimeMillis() < end) {
            ui { val i = second.bar.input; hints += i.hint.toString(); descs += i.contentDescription?.toString(); maxScroll = maxOf(maxScroll, i.scrollX) }
            Thread.sleep(100)
        }
        auto.setOnAccessibilityEventListener(null)
        val live = ui { _ ->
            var v: View? = second.bar.input; val found = ArrayList<String>()
            while (v != null) { if (v.accessibilityLiveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE) found += v.javaClass.simpleName; v = v.parent as? View }
            found
        }
        val ev = synchronized(events) { events.toList() }
        val announcements = ev.count { it.startsWith("TYPE_ANNOUNCEMENT") }
        val byType = ev.groupingBy { it.substringBefore(" live=") }.eachCount()
        ev.filter { it.startsWith("TYPE_ANNOUNCEMENT") }.forEach { Log.i("GalvHints", "announcement: $it") }
        check("a11y: events seen while rotating (14 s, after expand)", byType, true) // facts, logged for the report
        check("a11y: hint rotated through the examples", hints, hints.containsAll(listOf("add a rose", long, "water fern")))
        check("a11y: long hint scrolled", "max scrollX=$maxScroll", maxScroll > 0)
        check("a11y: no announcement", announcements, announcements == 0)
        check("a11y: no live region on the input or its parents", live, live.isEmpty())
        check("a11y: one fixed content description", descs, descs.size == 1 && desc0 != null && desc0.startsWith("Type a command, for example "))

        // (b) detach stops the rotator, attach again resumes it; destroy stops it
        // The bar re-adds itself on the next frame when removed (galvanizer-bar), so the stop is checked in the same step.
        val atDetach = ui { _ ->
            val p = second.bar.parent as ViewGroup
            p.removeView(second.bar)
            "running=${second.hints!!.running} enabled=${second.hints!!.enabled} attached=${second.bar.isAttachedToWindow}"
        }
        check("detach: rotator stopped", atDetach, atDetach.startsWith("running=false enabled=false attached=false"))
        check("bar re-added itself: rotator resumes", ui { second.hints!!.running },
            until(2000) { ui { second.bar.isAttachedToWindow && second.hints!!.running } })
        sc.close(); closed = true
        Thread.sleep(500)
        check("destroy: rotator stopped", "running=${second.hints!!.running} enabled=${second.hints!!.enabled}",
            !second.hints!!.running && !second.hints!!.enabled)

        assertTrue("failed: $fails", fails.isEmpty())
    }
}
