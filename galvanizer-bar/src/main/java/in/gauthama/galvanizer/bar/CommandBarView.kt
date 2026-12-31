package `in`.gauthama.galvanizer.bar

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.ViewGroup
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Overlay: a round toggle button (collapsed: placed clear of host obstacles, draggable, position remembered per screen)
 * that expands into [mic | text field], docked above the keyboard / bottom bars, plus a fake preview card above it.
 * With a [listener] set, the host drives the card instead (showBusy / showMessage / showConfirm / showChoices / showQuestion);
 * with no listener the bar behaves exactly as before.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class CommandBarView(private val activity: Activity, private val options: Galvanizer.Options, private val screenId: String) : FrameLayout(activity) {
    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    private fun round(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat(); stroke?.let { setStroke(dp(1), it) }
    }

    enum class Side { LEFT, RIGHT }

    private val size = dp(56)
    private val margin = dp(16)
    private val clearance = dp(8) // kept between the button and an obstacle
    /** Colours read once from the host theme (Material attributes, then framework ones, then the fixed colours). */
    val colors: BarColors = BarColors.read(activity)

    // ---- views -------------------------------------------------------------------------------------------------
    private val cardText = TextView(context).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTextColor(colors.onSurface) }
    private val confirm = Button(context).apply { text = "Confirm"; minHeight = dp(48); isAllCaps = false }
    private val cancel = Button(context).apply { text = "Cancel"; minHeight = dp(48); isAllCaps = false }

    /** Side by side; stacked (Confirm first) when a label would wrap, e.g. 320dp wide at font scale 2.0. */
    private inner class ButtonRow : LinearLayout(context) {
        init { arrange(false) }
        private fun arrange(vertical: Boolean) {
            orientation = if (vertical) VERTICAL else HORIZONTAL
            removeAllViews()
            if (vertical) { addView(confirm, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)); addView(cancel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
            else { addView(cancel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)); addView(confirm, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) }) }
        }
        override fun onMeasure(w: Int, h: Int) {
            if (orientation != HORIZONTAL) arrange(false)
            super.onMeasure(w, h)
            if (confirm.lineCount > 1 || cancel.lineCount > 1) { arrange(true); super.onMeasure(w, h) }
        }
    }

    private val cardTitle = TextView(context).apply { text = "Preview (fake)"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(colors.secondary) }
    private val buttonRow = ButtonRow()
    /** Host mode: an optional action (e.g. Undo) or one button per choice. */
    private val noteButtons = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    /**
     * The card's text and its option buttons scroll together, so a question with many options (and the keyboard up) keeps
     * every button reachable. The scrollbar stays visible and the edges fade, so more below is visible.
     */
    private val cardScroll = ScrollView(context).apply {
        isFocusable = false; isScrollbarFadingEnabled = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(24))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(cardText)
            addView(noteButtons, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        })
    }
    private var shownNote: Note? = null
    private var shownControls: List<Pair<String, () -> Unit>>? = null
    /**
     * Fixed controls below the scrolling text and options (Back, Skip, Done, Cancel; a summary's Cancel and Confirm):
     * one row, or rows of two when a label would wrap (large font, narrow screen). Hidden when there are none.
     */
    private inner class ControlRow : LinearLayout(context) {
        private var items: List<Button> = emptyList()
        private var perRow = 0
        init { orientation = VERTICAL; visibility = GONE }
        fun set(controls: List<Pair<String, () -> Unit>>) {
            items = controls.map { (l, f) -> Button(context).apply {
                text = l; isAllCaps = false; minHeight = dp(48); minWidth = 0; minimumWidth = 0; setPadding(dp(8), paddingTop, dp(8), paddingBottom)
                setOnClickListener { f() }
            } }
            visibility = if (items.isEmpty()) GONE else VISIBLE
            arrange(items.size)
        }
        private fun arrange(n: Int) {
            perRow = n; removeAllViews()
            items.chunked(maxOf(1, n)).forEach { row ->
                addView(LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    row.forEachIndexed { i, b -> (b.parent as? ViewGroup)?.removeView(b)
                        addView(b, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(8) }) }
                }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }
        override fun onMeasure(w: Int, h: Int) {
            if (perRow != items.size) arrange(items.size)
            super.onMeasure(w, h)
            if (items.size > 2 && items.any { it.lineCount > 1 }) { arrange(2); super.onMeasure(w, h) }
        }
    }
    private val controlRow = ControlRow()
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; background = round(colors.surface, 16, colors.outline)
        setPadding(dp(16), dp(12), dp(16), dp(8)); visibility = GONE
        addView(cardTitle)
        // Long text and option buttons scroll and shrink first, so Confirm/Cancel stay on screen on small screens / large fonts.
        addView(cardScroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f))
        addView(buttonRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(controlRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        ViewCompat.setAccessibilityPaneTitle(this, "Command preview")
    }
    val input = EditText(context).apply {
        id = R.id.galvanizer_input
        hint = "Type a command…"; setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT
        // Send = make the preview. No extract UI so the bar stays visible above a landscape keyboard.
        imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); minHeight = dp(48); background = null; setTextColor(colors.onSurface); setHintTextColor(colors.secondary)
        isSaveEnabled = false // state is saved through the SavedStateRegistry instead
    }
    private val mic = ImageButton(context).apply {
        setImageResource(R.drawable.galv_ic_mic); imageTintList = ColorStateList.valueOf(colors.secondary); background = null; contentDescription = "Voice input, not available in this prototype"
        isEnabled = false; minimumWidth = dp(48); minimumHeight = dp(48)
    }
    private val panel = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL; background = round(colors.surface, 28, colors.outline)
        setPadding(dp(4), 0, dp(12), 0)
        addView(mic, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(input, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }
    /** Card + text panel, docked at the bottom while expanded. The toggle is positioned separately (absolute). */
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; visibility = GONE }
    val toggle = ImageButton(context).apply {
        background = round(colors.accent, 28); imageTintList = ColorStateList.valueOf(colors.onAccent); contentDescription = "Galvanizer command bar"
    }

    // ---- state ---------------------------------------------------------------------------------------------------
    var expanded = false; private set
    private var preview: String? = null
    private var insets: WindowInsetsCompat? = null
    private val prefs = context.getSharedPreferences("galvanizer_bar", Context.MODE_PRIVATE)
    /** Wanted position: side + distance (dp) above the bottom of the safe area. Saved per screen when the user moves it. */
    private var side = if (options.end) Side.RIGHT else Side.LEFT
    private var fromBottomDp = 0
    private var lastObstacles: List<Rect> = emptyList()
    private var dragging = false
    private var grabX = 0f
    private var grabY = 0f

    /** Back: hides keyboard (system), then cancels the preview, then collapses; only enabled while expanded. */
    val back = object : androidx.activity.OnBackPressedCallback(false) { override fun handleOnBackPressed() = onBack() }
    private fun onBack() { if (preview != null) cancelPreview() else collapse() }

    private val moves = listOf(
        R.id.galvanizer_move_up to "Move button up", R.id.galvanizer_move_down to "Move button down",
        R.id.galvanizer_move_left to "Move button left", R.id.galvanizer_move_right to "Move button right",
        R.id.galvanizer_move_reset to "Reset button position",
    )

    init {
        id = R.id.galvanizer_bar
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO // the overlay itself; its children stay reachable
        column.addView(card, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f).apply { bottomMargin = dp(8) })
        column.addView(panel, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, size))
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        addView(toggle, LayoutParams(size, size, Gravity.TOP or Gravity.LEFT))
        prefs.getString("pos:$screenId", null)?.split(',')?.let { p ->
            runCatching { val s = Side.valueOf(p[0]); val f = p[1].toInt(); side = s; fromBottomDp = f }
        }

        toggle.setOnClickListener { if (expanded) collapse() else expand() }
        // Short tap = expand/collapse; long-press = drag (collapsed and no preview only).
        val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean { toggle.performClick(); return true }
            override fun onLongPress(e: MotionEvent) {
                if (expanded || preview != null) return
                dragging = true; grabX = e.x; grabY = e.y
                toggle.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                toggle.animate().cancel(); toggle.animate().scaleX(1.15f).scaleY(1.15f).setDuration(100).start()
            }
        })
        toggle.setOnTouchListener { _, ev ->
            gestures.onTouchEvent(ev)
            if (dragging) when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val o = IntArray(2).also(::getLocationOnScreen); val s = safe()
                    toggle.translationX = (ev.rawX - o[0] - grabX).coerceIn(s.left.toFloat(), (s.right - size).toFloat())
                    toggle.translationY = (ev.rawY - o[1] - grabY).coerceIn(s.top.toFloat(), (s.bottom - size).toFloat())
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragging = false; toggle.animate().scaleX(1f).scaleY(1f).setDuration(100).start(); drop() }
            }
            true
        }
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND || action == EditorInfo.IME_NULL) { submit(); true } else false
        }
        confirm.setOnClickListener {
            val h = hostConfirm
            if (h != null) { hostConfirm = null; preview = null; render(); h.first() }
            else { closePreview("Done (fake). Nothing was changed."); input.setText("") }
        }
        cancel.setOnClickListener { cancelPreview() }
        ViewCompat.setAccessibilityDelegate(toggle, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, if (expanded) "collapse" else "expand"))
                info.addAction(if (expanded) AccessibilityActionCompat.ACTION_COLLAPSE else AccessibilityActionCompat.ACTION_EXPAND)
                if (!expanded && preview == null) moves.forEach { (id, label) -> info.addAction(AccessibilityActionCompat(id, label)) }
            }
            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean = when (action) {
                AccessibilityNodeInfoCompat.ACTION_EXPAND -> { expand(); true }
                AccessibilityNodeInfoCompat.ACTION_COLLAPSE -> { collapse(); true }
                R.id.galvanizer_move_up -> move(0, +1)
                R.id.galvanizer_move_down -> move(0, -1)
                R.id.galvanizer_move_left -> move(-1, 0)
                R.id.galvanizer_move_right -> move(+1, 0)
                R.id.galvanizer_move_reset -> reset()
                else -> super.performAccessibilityAction(host, action, args)
            }
        })
        // Insets: system bars, cutouts, gesture edges, keyboard; follow the keyboard while it animates.
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, i -> insets = i; place(false); i }
        ViewCompat.setWindowInsetsAnimationCallback(this, object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            override fun onProgress(i: WindowInsetsCompat, running: MutableList<WindowInsetsAnimationCompat>): WindowInsetsCompat { insets = i; place(false); return i }
            // A keyboard animation cut short (a sheet opening while the keyboard closes) can end on a frame that still has
            // the keyboard up, after the final insets came in. Read the final insets when it ends, so no frame stays saved.
            override fun onEnd(animation: WindowInsetsAnimationCompat) { ViewCompat.getRootWindowInsets(this@CommandBarView)?.let { insets = it; place(false) } }
        })
        // Fallback for hosts without OnBackPressedDispatcher (plain Activity): Back while focus is inside the bar.
        val backKey = OnKeyListener { _, code, ev -> if (code == KeyEvent.KEYCODE_BACK && back.isEnabled && activity !is androidx.activity.ComponentActivity) { if (ev.action == KeyEvent.ACTION_UP) onBack(); true } else false }
        listOf(toggle, input, confirm, cancel).forEach { it.setOnKeyListener(backKey) }
        render()
    }

    // ---- obstacle tracking -------------------------------------------------------------------------------------
    // Obstacles can move without a layout pass (scrolling, animation), so their bounds are compared before each frame.
    private val preDraw = ViewTreeObserver.OnPreDrawListener { obstaclesChanged(); true }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); Obstacles.bar(this, true); viewTreeObserver.addOnPreDrawListener(preDraw) }
    override fun onDetachedFromWindow() { Obstacles.bar(this, false); viewTreeObserver.removeOnPreDrawListener(preDraw); super.onDetachedFromWindow() }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); post { lastObstacles = obstacles(); place(false) } }
    /**
     * Shown again (this view or a parent): read the current insets instead of the saved copy. A second guard next to
     * onEnd above: whatever left [insets] stale while the host hid the bar, [place] would keep the button invisible
     * until the keyboard opened and closed again.
     */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isShown && isAttachedToWindow) {
            ViewCompat.getRootWindowInsets(this)?.let { insets = it; place(false) }
        }
    }

    internal fun obstaclesChanged() {
        val now = obstacles()
        if (now != lastObstacles) { lastObstacles = now; place(true) }
    }

    /** Host obstacles in overlay coordinates, plus the legacy bottomOffsetDp band while the keyboard is closed. */
    private fun obstacles(): List<Rect> {
        if (!isAttachedToWindow || width == 0) return emptyList()
        val o = IntArray(2).also(::getLocationInWindow)
        val list = Obstacles.rects(rootView).map { Rect(it.left - o[0], it.top - o[1], it.right - o[0], it.bottom - o[1]) }.toMutableList()
        if (options.bottomOffsetDp > 0 && ime() == 0) {
            val bottom = height - sysBottom()
            list += Rect(0, bottom - dp(options.bottomOffsetDp), width, bottom)
        }
        return list
    }

    // ---- geometry ----------------------------------------------------------------------------------------------
    private fun ins(type: Int) = insets?.getInsets(type) ?: androidx.core.graphics.Insets.NONE
    private fun bars() = ins(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
    private fun ime() = ins(WindowInsetsCompat.Type.ime()).bottom
    private fun sysBottom() = max(bars().bottom, ins(WindowInsetsCompat.Type.mandatorySystemGestures()).bottom)

    /** Where the collapsed button may sit: inside bars and cutouts, with a margin, clear of the back-gesture edges. */
    private fun safe(): Rect {
        val b = bars(); val gest = ins(WindowInsetsCompat.Type.systemGestures())
        return Rect(
            max(b.left + margin, gest.left + dp(4)), b.top + margin,
            width - max(b.right + margin, gest.right + dp(4)), height - sysBottom() - margin,
        )
    }

    private fun rectFor(s: Side, fromBottomPx: Int): Rect {
        val a = safe()
        val x = if (s == Side.LEFT) a.left else a.right - size
        val y = (a.bottom - size - fromBottomPx).coerceIn(a.top, max(a.top, a.bottom - size))
        return Rect(x, y, x + size, y + size)
    }

    private fun free(r: Rect, obs: List<Rect>) = obs.none { o -> Rect.intersects(Rect(o).apply { inset(-clearance, -clearance) }, r) }

    /**
     * Nearest spot clear of obstacles, on the wanted edge or the other one.
     * [dir] > 0 searches only upward on the wanted edge (accessibility "move up"), < 0 only downward.
     */
    private fun resolve(s: Side, fromBottomPx: Int, dir: Int = 0): Pair<Side, Int> {
        val obs = lastObstacles
        val want = rectFor(s, fromBottomPx)
        if (free(want, obs)) return s to fromBottomPx
        val span = max(0, safe().height() - size); val step = dp(4)
        var best: Pair<Side, Int>? = null; var bestD = Double.MAX_VALUE
        for (sd in listOf(s, if (s == Side.LEFT) Side.RIGHT else Side.LEFT)) {
            var fb = 0
            while (fb <= span) {
                val ok = when { sd != s || dir == 0 -> true; dir > 0 -> fb > fromBottomPx; else -> fb < fromBottomPx }
                val r = rectFor(sd, fb)
                if (ok && free(r, obs)) {
                    val d = hypot((r.centerX() - want.centerX()).toDouble(), (r.centerY() - want.centerY()).toDouble())
                    if (d < bestD) { bestD = d; best = sd to fb }
                }
                fb += step
            }
        }
        return best ?: (s to fromBottomPx) // nowhere free: keep the wanted spot rather than vanish
    }

    /** Distance from the overlay bottom to the docked bar: above the keyboard or system bar, and above bottom obstacles in its
     *  band, wide (a navigation bar) or narrow (the host's FAB): the docked bar spans the width, so it would cover either. */
    private fun dockBottom(): Int {
        val ime = ime()
        val base = height - (if (ime > 0) max(ime, sysBottom()) + dp(8) else sysBottom() + margin)
        var line = base
        for (o in lastObstacles.sortedByDescending { it.bottom }) {
            if (o.top < line && o.bottom >= line - dp(24)) line = o.top - dp(8)
        }
        // Small screen + large font (e.g. 320x533dp landscape at 2.0): if the preview's buttons would not fit above the
        // bottom bars, dock over them while the preview is open; Confirm/Cancel must stay fully visible.
        if ((preview != null || note?.controls?.isNotEmpty() == true) && line - (bars().top + margin) < size + dp(8) + cardMinHeight()) line = base
        return height - line
    }

    /** Card height with one line of text: header + buttons + paddings. */
    private fun cardMinHeight(): Int {
        // EXACTLY the card's inner width: this measures the live rows, and may run between layouts (keyboard insets). An
        // AT_MOST width left the controls at their averaged wrap widths ("Back" | "Canc/el" in a narrow row) until the next layout.
        val inner = if (card.width > 0) card.width - card.paddingLeft - card.paddingRight else width - 2 * margin - card.paddingLeft - card.paddingRight
        val w = MeasureSpec.makeMeasureSpec(max(0, inner), MeasureSpec.EXACTLY)
        val u = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val header = card.getChildAt(0).apply { measure(w, u) }.measuredHeight
        val buttons = if (buttonRow.visibility == GONE) 0 else buttonRow.apply { measure(w, u) }.measuredHeight
        val controls = if (controlRow.visibility == GONE) 0 else controlRow.apply { measure(w, u) }.measuredHeight
        return header + buttons + controls + cardText.lineHeight + card.paddingTop + card.paddingBottom
    }

    /** Positions the toggle (collapsed: resolved spot; expanded: docked) and the docked column. */
    private fun place(animate: Boolean) {
        if (width == 0 || height == 0 || dragging) return
        val b = bars()
        val target: Rect
        if (expanded) {
            val db = dockBottom()
            val x = if (side == Side.LEFT) b.left + margin else width - b.right - margin - size
            target = Rect(x, height - db - size, x + size, height - db)
            if (column.paddingBottom != db || column.paddingTop != b.top + margin) column.setPadding(b.left + margin, b.top + margin, b.right + margin, db)
            (panel.layoutParams as LinearLayout.LayoutParams).let {
                val m = size + dp(8); val l = if (side == Side.LEFT) m else 0; val r = if (side == Side.RIGHT) m else 0
                if (it.leftMargin != l || it.rightMargin != r) { it.leftMargin = l; it.rightMargin = r; panel.layoutParams = it }
            }
        } else {
            val (s, fb) = resolve(side, dp(fromBottomDp))
            target = rectFor(s, fb)
        }
        // The host's own keyboard is up and the bar is collapsed: step aside instead of floating over e.g. a chat Send button.
        toggle.visibility = if (!expanded && ime() > 0) INVISIBLE else VISIBLE
        val tx = target.left.toFloat(); val ty = target.top.toFloat()
        if (animate && toggle.isLaidOut && toggle.visibility == VISIBLE) {
            if (abs(toggle.translationX - tx) > 1 || abs(toggle.translationY - ty) > 1) toggle.animate().translationX(tx).translationY(ty).setDuration(180).start()
        } else { toggle.animate().cancel(); toggle.translationX = tx; toggle.translationY = ty }
    }

    // ---- moving --------------------------------------------------------------------------------------------------
    private fun drop() {
        val a = safe()
        val s = if (toggle.translationX + size / 2 < width / 2) Side.LEFT else Side.RIGHT // snap to the nearest edge
        val fb = (a.bottom - size - toggle.translationY.toInt()).coerceAtLeast(0)
        setWanted(resolve(s, fb))
        announce("Button moved to ${where()}")
    }

    private fun move(dx: Int, dy: Int): Boolean {
        if (expanded || preview != null) return false
        val cur = resolve(side, dp(fromBottomDp))
        val s = when { dx < 0 -> Side.LEFT; dx > 0 -> Side.RIGHT; else -> cur.first }
        val span = max(0, safe().height() - size)
        val fb = (cur.second + dy * dp(72)).coerceIn(0, span)
        setWanted(resolve(s, fb, dy))
        announce("Button moved to ${where()}")
        return true
    }

    private fun reset(): Boolean {
        if (expanded || preview != null) return false
        prefs.edit().remove("pos:$screenId").apply()
        side = if (options.end) Side.RIGHT else Side.LEFT; fromBottomDp = 0
        place(true); announce("Button position reset to ${where()}")
        return true
    }

    private fun setWanted(p: Pair<Side, Int>) {
        side = p.first; fromBottomDp = Math.round(p.second / resources.displayMetrics.density)
        prefs.edit().putString("pos:$screenId", "${side.name},$fromBottomDp").apply()
        place(true)
    }

    private fun where(): String {
        val (s, fb) = resolve(side, dp(fromBottomDp)); val span = max(1, safe().height() - size)
        val v = when { fb < span / 3 -> "bottom"; fb < 2 * span / 3 -> "middle"; else -> "top" }
        return "$v ${s.name.lowercase()}"
    }

    // ---- expand / collapse / preview ----------------------------------------------------------------------------
    fun expand() {
        if (expanded) return
        expanded = true; render(); focusInput(); announce("Command bar expanded")
        listener?.onExpanded()
    }

    fun collapse() {
        if (!expanded) return
        if (preview != null) { announce("Confirm or cancel the preview first"); card.animate().translationX(dp(8).toFloat()).withEndAction { card.translationX = 0f }.setDuration(80).start(); return }
        hideKeyboard(); input.clearFocus(); expanded = false; note = null; render(); announce("Command bar collapsed")
        listener?.onCollapsed()
        // TalkBack: the focused field just disappeared; keep accessibility focus on the button instead of jumping to the top.
        toggle.post { toggle.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
    }

    private fun submit() {
        val t = input.text.toString().trim()
        if (t.isEmpty()) return
        listener?.let { l -> note = null; input.setText(""); hideKeyboard(); render(); l.onSubmit(t); return }
        preview = t; hideKeyboard(); render()
        announce("Preview: ${cardText.text}. Confirm or Cancel.")
        confirm.requestFocus()
    }

    private fun closePreview(msg: String) { preview = null; render(); announce(msg) }

    private fun cancelPreview() {
        val h = hostConfirm
        hostConfirm = null; closePreview("Cancelled"); focusInput()
        h?.second?.invoke()
    }

    // ---- host API (additive; main thread only) -----------------------------------------------------------------
    /** Set by the host to drive the bar. Null (default) keeps the built-in fake preview. */
    interface Listener {
        fun onExpanded() {}
        fun onCollapsed() {}
        /** Send pressed with non-empty text; the field is cleared. */
        fun onSubmit(text: String)
    }
    var listener: Listener? = null

    private open class Note(val text: String, val busy: Boolean = false, val buttons: List<Pair<String, () -> Unit>> = emptyList(),
                            val controls: List<Pair<String, () -> Unit>> = emptyList(), val lines: Boolean = false, val spoken: String? = text)
    private var note: Note? = null
    private var hostConfirm: Pair<() -> Unit, () -> Unit>? = null

    private fun setNote(n: Note?) { hostConfirm = null; preview = null; note = n; render(); n?.spoken?.let { announce(it) } }

    /** "Getting ready…", "Thinking…": input disabled until the next show call. */
    fun showBusy(message: String) = setNote(Note(message, busy = true))
    /** A result or error; [action] adds one button (e.g. "Undo"). */
    fun showMessage(message: String, action: Pair<String, () -> Unit>? = null) =
        setNote(Note(message, buttons = listOfNotNull(action?.let { (l, f) -> l to { setNote(null); f() } })))
    /** Preview + Confirm / Cancel. Blocks collapse and drag like the built-in preview; Back = Cancel. */
    fun showConfirm(preview: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
        note = null; this.preview = preview; hostConfirm = onConfirm to onCancel
        hideKeyboard(); render(); announce("$preview. Confirm or Cancel."); confirm.requestFocus()
    }
    /** One button per choice (e.g. Unsure candidates). */
    fun showChoices(prompt: String, choices: List<Pair<String, () -> Unit>>) =
        setNote(Note(prompt, buttons = choices.map { (l, f) -> l to { setNote(null); f() } }))
    /**
     * One button per choice in the scrolling area, and [controls] (e.g. Back, Skip, Done, Cancel) in a fixed row below
     * it, so they stay on screen however many choices there are. With no [choices] the field gets focus for the answer.
     * [announcement]: what TalkBack says (null: nothing, e.g. the same question drawn again).
     */
    fun showChoices(prompt: String, choices: List<Pair<String, () -> Unit>>, controls: List<Pair<String, () -> Unit>>, announcement: String? = prompt) {
        setNote(Note(prompt, buttons = choices.map { (l, f) -> l to { setNote(null); f() } }, controls = controls.map { (l, f) -> l to { setNote(null); f() } },
            spoken = announcement))
        if (choices.isEmpty()) focusInput()
    }
    /**
     * A summary to check before it runs: [title], one button per line (tap to change it; start-aligned) in the scrolling
     * area, and Cancel and Confirm fixed below. The keyboard is closed. TalkBack says [announcement] (null: nothing) and
     * reads each line as "label: value", with "double tap to change".
     */
    fun showSummary(title: String, lines: List<Pair<String, () -> Unit>>, onConfirm: () -> Unit, onCancel: () -> Unit, announcement: String? = title) {
        hideKeyboard()
        setNote(Note(title, buttons = lines.map { (l, f) -> l to { setNote(null); f() } }, lines = true,
            controls = listOf("Cancel" to { setNote(null); onCancel() }, "Confirm" to { setNote(null); onConfirm() }), spoken = announcement))
    }
    /** A question; the field gets focus for the answer. [onCancel] adds a Cancel button. */
    fun showQuestion(question: String, onCancel: (() -> Unit)? = null) {
        setNote(Note(question, buttons = listOfNotNull(onCancel?.let { f -> "Cancel" to { setNote(null); f() } }))); focusInput()
    }
    /** Puts [text] back in the field (e.g. a dropped answer, to be sent again as a new command). */
    fun setInput(text: String) { input.setText(text); if (expanded) focusInput() }
    /** Removes the card (not a pending confirm). */
    fun clearCard() { if (hostConfirm == null) setNote(null) }
    /**
     * The mic button, for host voice input. Never called: it stays the disabled placeholder. Disabled is shown dimmed,
     * not hidden; [description] is what TalkBack says (also why it is disabled); [listening] tints it and sets its state.
     */
    fun setMic(enabled: Boolean, description: String, listening: Boolean = false, onTap: (() -> Unit)? = null) {
        mic.isEnabled = enabled
        mic.alpha = if (enabled) 1f else 0.38f
        mic.contentDescription = description
        mic.setOnClickListener(onTap?.let { f -> OnClickListener { f() } })
        if (listening) mic.setColorFilter(0xFFD93025.toInt(), PorterDuff.Mode.SRC_IN) else mic.clearColorFilter()
        ViewCompat.setStateDescription(mic, if (listening) "listening" else null)
    }
    /** Text on the card, or null when no card is shown (for tests and accessibility checks). */
    val cardMessage: String? get() = if (card.visibility == VISIBLE) cardText.text.toString() else null

    private fun focusInput() {
        input.requestFocus(); input.setSelection(input.text.length)
        input.post { WindowCompat.getInsetsController(activity.window, input).show(WindowInsetsCompat.Type.ime()) }
    }

    private fun hideKeyboard() = WindowCompat.getInsetsController(activity.window, input).hide(WindowInsetsCompat.Type.ime())

    private fun render() {
        column.visibility = if (expanded) VISIBLE else GONE
        card.visibility = if (preview != null || note != null) VISIBLE else GONE
        cardText.text = preview?.let { if (hostConfirm != null) it else "Would run: “$it”" } ?: note?.text
        cardTitle.text = if (hostConfirm != null) "Confirm" else "Preview (fake)"
        cardTitle.visibility = if (preview != null) VISIBLE else GONE
        buttonRow.visibility = if (preview != null) VISIBLE else GONE
        input.isEnabled = note?.busy != true
        noteButtons.removeAllViews()
        if (preview == null) note?.buttons?.forEach { (label, f) ->
            noteButtons.addView(Button(context).apply {
                text = label; minHeight = dp(48); isAllCaps = false; setOnClickListener { f() }
                if (note?.lines == true) {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    // TalkBack: "Which plant: basil, double tap to change"
                    ViewCompat.replaceAccessibilityAction(this, androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                        "change") { v, _ -> v.performClick(); true }
                }
            }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val controls = if (preview == null) note?.controls else null
        if (controls !== shownControls) { shownControls = controls; controlRow.set(controls.orEmpty()) }
        // A new message or question starts at its top.
        if (note !== shownNote || preview != null) { shownNote = note; cardScroll.scrollTo(0, 0) }
        toggle.setImageResource(if (expanded) R.drawable.galv_ic_close else R.drawable.galv_ic_bolt)
        ViewCompat.setStateDescription(toggle, when { preview != null -> "expanded, preview open"; expanded -> "expanded"; else -> "collapsed" })
        // Collapsing and dragging are blocked while the preview is open: shown dimmed, and said when tapped.
        toggle.alpha = if (preview != null) 0.5f else 1f
        back.isEnabled = expanded || preview != null
        place(false)
    }

    private fun announce(s: String) = @Suppress("DEPRECATION") toggle.announceForAccessibility(s)

    // Fallback for hosts that are not a SavedStateRegistryOwner (plain android.app.Activity): normal view state, id-keyed.
    override fun onSaveInstanceState(): android.os.Parcelable = Bundle().apply { putParcelable("super", super.onSaveInstanceState()); putBundle("bar", save()) }
    override fun onRestoreInstanceState(state: android.os.Parcelable?) {
        val b = state as? Bundle
        @Suppress("DEPRECATION") super.onRestoreInstanceState(b?.getParcelable("super"))
        if (activity !is androidx.savedstate.SavedStateRegistryOwner) b?.getBundle("bar")?.let(::restore)
    }

    internal fun save() = Bundle().apply {
        putBoolean("expanded", expanded); putString("preview", if (hostConfirm != null) null else preview); putString("text", input.text.toString()); putBoolean("focused", input.hasFocus())
    }

    internal fun restore(b: Bundle) {
        expanded = b.getBoolean("expanded"); preview = b.getString("preview"); input.setText(b.getString("text") ?: "")
        render()
        if (expanded && preview == null && b.getBoolean("focused")) post { focusInput() }
    }
}
