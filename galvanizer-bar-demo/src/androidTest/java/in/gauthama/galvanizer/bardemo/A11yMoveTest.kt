package `in`.gauthama.galvanizer.bardemo

import android.app.UiAutomation
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Performs the bar's custom accessibility actions the way TalkBack's actions menu does (AccessibilityNodeInfo.performAction),
 * with TalkBack left running (FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES). Screenshots go to the demo's external files dir.
 */
@RunWith(AndroidJUnit4::class)
class A11yMoveTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ua: UiAutomation = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val out = inst.targetContext.getExternalFilesDir(null)!!

    private fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (n == null) return null
        if (n.contentDescription?.toString() == "Galvanizer command bar") return n
        for (i in 0 until n.childCount) find(n.getChild(i))?.let { return it }
        return null
    }
    /** The demo's button in the active window; retried because the window root can be briefly null or stale. */
    private fun node(): AccessibilityNodeInfo {
        repeat(40) {
            val root = ua.rootInActiveWindow
            if (root?.packageName?.toString() == inst.targetContext.packageName) find(root)?.let { it.refresh(); return it }
            Thread.sleep(250)
        }
        error("button not found in ${ua.rootInActiveWindow?.packageName}")
    }
    /** Bounds once they stop changing (the move animates). */
    private fun bounds(): Rect {
        var last = Rect(-1, -1, -1, -1)
        repeat(20) { val r = Rect().also { node().getBoundsInScreen(it) }; if (r == last) return r; last = r; Thread.sleep(150) }
        return last
    }
    private fun act(label: String): Rect {
        val n = node(); val a = n.actionList.first { it.label?.toString() == label }
        assertTrue(label, n.performAction(a.id)); Thread.sleep(400); return bounds()
    }
    private fun shot(name: String) = ua.takeScreenshot()?.let { File(out, "$name.png").outputStream().use { o -> it.compress(Bitmap.CompressFormat.PNG, 100, o) } }

    @Test fun moveAndResetActions() {
        val ctx = inst.targetContext
        ctx.getSharedPreferences("galvanizer_bar", 0).edit().clear().commit()
        // Started through the shell: a plain startActivity from the (background) test process is blocked by
        // background-activity-start rules, which left another app in front.
        ua.executeShellCommand("am start -W -n ${ctx.packageName}/.ObstacleActivity --ez show false").close()
        Thread.sleep(2000)
        val labels = node().actionList.mapNotNull { it.label?.toString() }
        println("ACTIONS: $labels")
        for (l in listOf("Move button up", "Move button down", "Move button left", "Move button right", "Reset button position")) assertTrue("missing $l", l in labels)
        val start = bounds(); shot("a11y_0_start")
        val up = act("Move button up"); shot("a11y_1_up"); assertTrue("up moved $start -> $up", up.top < start.top)
        val left = act("Move button left"); shot("a11y_2_left"); assertTrue("left moved $up -> $left", left.left < up.left); assertEquals("left keeps height", up.top, left.top)
        val down = act("Move button down"); shot("a11y_3_down"); assertTrue("down moved $left -> $down", down.top > left.top)
        val right = act("Move button right"); shot("a11y_4_right"); assertTrue("right moved $down -> $right", right.left > down.left)
        act("Move button up"); act("Move button left")
        val reset = act("Reset button position"); shot("a11y_5_reset"); assertEquals(start, reset)
        // Expanded: the move actions are withdrawn.
        node().performAction(AccessibilityNodeInfo.ACTION_EXPAND); Thread.sleep(1200)
        val expandedLabels = node().actionList.mapNotNull { it.label?.toString() }
        println("EXPANDED ACTIONS: $expandedLabels"); shot("a11y_6_expanded")
        assertTrue(expandedLabels.none { it.startsWith("Move") })
        node().performAction(AccessibilityNodeInfo.ACTION_COLLAPSE); Thread.sleep(800)
        println("BOUNDS start=$start up=$up left=$left down=$down right=$right reset=$reset")
    }
}
