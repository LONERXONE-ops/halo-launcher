package com.lonerxone.halo.launcher

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Editing the home screen with iOS and One UI inspired polish:
 * press and hold the wallpaper or an item to enter edit mode. Then:
 *  - drag any item freely while neighbors glide out of the way in real time;
 *  - drag any edge or corner handle on a widget, clock, folder or stack to resize it live;
 *  - tap the size pill to step through preset sizes;
 *  - tap the minus button to remove it;
 *  - tap Done (or Home, or Back) to finish.
 */

const val RESIZE_LEFT = 1
const val RESIZE_TOP = 2
const val RESIZE_RIGHT = 4
const val RESIZE_BOTTOM = 8

/** Subtle rounded frame, 4 corner brackets, and 4 edge grips for live resizing in edit mode. */
@SuppressLint("ViewConstructor")
class ResizeHandles(context: Context) : View(context) {
    var active = false
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }
    var blocked = false
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(1.4f)
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(5f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(110, 0, 0, 0)
    }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(3.2f)
        strokeCap = Paint.Cap.ROUND
    }
    private val edgeBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(3.2f)
        strokeCap = Paint.Cap.ROUND
    }
    private val arcRect = RectF()
    private val rRect = RectF()

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val inset = dpf(2f)
        val rad = dpf(26f).coerceAtMost(minOf(w, h) * 0.42f)
        rRect.set(inset, inset, w - inset, h - inset)

        val mainCol = when {
            blocked -> Color.argb(240, 255, 69, 58)
            active -> Color.WHITE
            else -> Color.argb(215, 255, 255, 255)
        }
        rimPaint.color = when {
            blocked -> Color.argb(210, 255, 69, 58)
            active -> Color.argb(220, 255, 255, 255)
            else -> Color.argb(72, 255, 255, 255)
        }
        c.drawRoundRect(rRect, rad, rad, rimPaint)

        // Four corner brackets matching the rounded card radius.
        val d = rad * 2f
        val sweep = if (active) 48f else 38f
        val halfSweep = sweep / 2f
        gripPaint.color = mainCol
        gripPaint.strokeWidth = dpf(if (active) 4f else 3.2f)

        val corners = arrayOf(
            floatArrayOf(rRect.left, rRect.top, 225f - halfSweep),
            floatArrayOf(rRect.right - d, rRect.top, 315f - halfSweep),
            floatArrayOf(rRect.right - d, rRect.bottom - d, 45f - halfSweep),
            floatArrayOf(rRect.left, rRect.bottom - d, 135f - halfSweep),
        )
        for (k in corners) {
            arcRect.set(k[0], k[1], k[0] + d, k[1] + d)
            c.drawArc(arcRect, k[2], sweep, false, shadowPaint)
            c.drawArc(arcRect, k[2], sweep, false, gripPaint)
        }

        // Four subtle edge pill bars when big enough to distinguish cleanly.
        val barH = dpf(if (active) 22f else 15f).coerceAtMost(w * 0.24f)
        val barV = dpf(if (active) 22f else 15f).coerceAtMost(h * 0.24f)
        edgeBarPaint.color = when {
            blocked -> Color.argb(220, 255, 69, 58)
            active -> Color.WHITE
            else -> Color.argb(150, 255, 255, 255)
        }
        if (w > dpf(72f)) {
            val cx = w / 2f
            c.drawLine(cx - barH, rRect.top, cx + barH, rRect.top, shadowPaint)
            c.drawLine(cx - barH, rRect.top, cx + barH, rRect.top, edgeBarPaint)
            c.drawLine(cx - barH, rRect.bottom, cx + barH, rRect.bottom, shadowPaint)
            c.drawLine(cx - barH, rRect.bottom, cx + barH, rRect.bottom, edgeBarPaint)
        }
        if (h > dpf(72f)) {
            val cy = h / 2f
            c.drawLine(rRect.left, cy - barV, rRect.left, cy + barV, shadowPaint)
            c.drawLine(rRect.left, cy - barV, rRect.left, cy + barV, edgeBarPaint)
            c.drawLine(rRect.right, cy - barV, rRect.right, cy + barV, shadowPaint)
            c.drawLine(rRect.right, cy - barV, rRect.right, cy + barV, edgeBarPaint)
        }
    }
}

/** Something on the home screen that can be moved or resized in edit mode. */
@SuppressLint("ViewConstructor")
class Cell(
    context: Context,
    private val editor: Editor,
    val zone: String,
    val itemId: String,
    val content: View?,
    removable: Boolean = true,
    sizeLabel: String? = null,
    /** Long-press starts edit mode (off for app icons, whose long-press opens their menu). */
    private val longPressEdits: Boolean = true,
    /** For icons: put the minus this far left of centre instead of in the corner. */
    minusFromCentre: Int = -1,
    /** True when edges and corners can be dragged to resize in real time. */
    private val resizable: Boolean = false,
) : FrameLayout(context) {
    private val longPress = Runnable {
        if (!editor.editing) {
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            // Keep this finger: moving it now drags this item.
            parent?.requestDisallowInterceptTouchEvent(true)
            editor.enter()
        }
    }
    private val minus: View?
    private val sizePill: TextView?
    private val handles: ResizeHandles?
    private val dimBadge: TextView?
    private var jiggle: ObjectAnimator? = null
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop * 0.6f
    var onRemove: (() -> Unit)? = null
    var onSize: (() -> Unit)? = null
    /** A tap in edit mode (not on a badge): e.g. open this item's settings. */
    var onEditTap: (() -> Unit)? = null
    /** An empty slot that keeps the place of the item being dragged. */
    val placeholder = content == null

    init {
        clipChildren = false
        clipToPadding = false
        if (content != null) addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        handles = if (resizable && content != null) ResizeHandles(context).apply {
            elevation = dpf(5f)
            visibility = GONE
        } else {
            null
        }
        handles?.let { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
        dimBadge = if (resizable && content != null) context.text(11.5f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = context.round(Color.argb(225, 22, 22, 26), dpf(12f)).apply {
                setStroke(dp(1), Color.argb(90, 255, 255, 255))
            }
            elevation = dpf(10f)
            visibility = GONE
        } else {
            null
        }
        dimBadge?.let {
            addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, dp(24), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(10)
            })
        }
        minus = if (removable && content != null) View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(235, 44, 44, 48))
                setStroke(dp(1), Color.argb(70, 255, 255, 255))
            }
            foreground = context.getDrawable(R.drawable.ic_minus)
            elevation = dpf(7f)
            visibility = GONE
        } else {
            null
        }
        minus?.let {
            if (minusFromCentre >= 0) {
                addView(it, LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                    leftMargin = -minusFromCentre + dp(3)
                    topMargin = dp(1)
                })
            } else {
                addView(it, LayoutParams(dp(24), dp(24), Gravity.TOP or Gravity.START).apply {
                    leftMargin = dp(14)
                    topMargin = dp(14)
                })
            }
        }
        sizePill = if (sizeLabel != null && content != null) context.text(11f, Color.BLACK, bold = true).apply {
            text = sizeLabel
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = context.round(Palette.INK, dpf(12f))
            elevation = dpf(7f)
            visibility = GONE
        } else {
            null
        }
        sizePill?.let {
            addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, dp(24), Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = dp(14)
                bottomMargin = dp(14)
            })
        }
        if (placeholder) {
            background = GradientDrawable().apply {
                cornerRadius = dpf(24f)
                setColor(Color.argb(28, 255, 255, 255))
                setStroke(dp(1), Color.argb(60, 255, 255, 255), dpf(6f), dpf(5f))
            }
        }
        editor.register(this)
    }

    fun setResizeState(active: Boolean, label: String?, blocked: Boolean) {
        handles?.active = active
        handles?.blocked = blocked
        val db = dimBadge ?: return
        if (active && label != null) {
            db.text = label
            db.visibility = VISIBLE
            stopJiggle()
            minus?.alpha = 0.2f
            sizePill?.alpha = 0.2f
        } else {
            db.visibility = GONE
            minus?.alpha = 1f
            sizePill?.alpha = 1f
            if (editor.editing && !editor.isFloating(this) && !placeholder && Prefs.animations(context)) startJiggle()
        }
    }

    /** Re-sizes the cell's inner content immediately during drag-resize. */
    fun relayoutLive(leftPx: Int, topPx: Int, rightPx: Int, bottomPx: Int) {
        val w = (rightPx - leftPx).coerceAtLeast(1)
        val h = (bottomPx - topPx).coerceAtLeast(1)
        measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
        )
        layout(leftPx, topPx, leftPx + w, topPx + h)
        content?.invalidateGlass()
    }

    /** Detects which resize edge/corner handle (if any) a touch down landed on. */
    private fun resizeEdgeAt(x: Float, y: Float): Int {
        if (!resizable || placeholder || handles?.visibility != VISIBLE) return 0
        if (width < dp(48) || height < dp(48)) return 0
        val corner = dp(28)
        val edge = dp(18)
        val nearL = x <= edge
        val nearR = x >= width - edge
        val nearT = y <= edge
        val nearB = y >= height - edge
        val inCornerL = x <= corner
        val inCornerR = x >= width - corner
        val inCornerT = y <= corner
        val inCornerB = y >= height - corner
        var flags = 0
        when {
            inCornerL && inCornerT -> flags = RESIZE_LEFT or RESIZE_TOP
            inCornerR && inCornerT -> flags = RESIZE_RIGHT or RESIZE_TOP
            inCornerR && inCornerB -> flags = RESIZE_RIGHT or RESIZE_BOTTOM
            inCornerL && inCornerB -> flags = RESIZE_LEFT or RESIZE_BOTTOM
            nearL -> flags = RESIZE_LEFT
            nearR -> flags = RESIZE_RIGHT
            nearT -> flags = RESIZE_TOP
            nearB -> flags = RESIZE_BOTTOM
        }
        return flags
    }

    /** Has been on screen (so once it's off screen again, it's gone for good). */
    var wasAttached = false
        private set

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        wasAttached = true
        setEditing(editor.editing, animate = false)
    }

    override fun onDetachedFromWindow() {
        jiggle?.cancel()
        jiggle = null
        super.onDetachedFromWindow()
    }

    fun setEditing(want: Boolean, animate: Boolean = true) {
        // While lifted and dragged, it just floats: no badges, no wobble.
        val on = want && !editor.isFloating(this)
        for (v in listOfNotNull(minus, sizePill, handles)) {
            if (on && v.visibility != VISIBLE) {
                v.visibility = VISIBLE
                if (animate) {
                    if (v === handles) {
                        v.alpha = 0f
                        v.animate().alpha(1f).setStartDelay(0).setDuration(220).start()
                    } else {
                        v.scaleX = 0f
                        v.scaleY = 0f
                        v.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(260).setInterpolator(OvershootInterpolator(2.4f)).start()
                    }
                }
            } else if (!on && v.visibility == VISIBLE) {
                if (animate) {
                    if (v === handles) {
                        v.animate().alpha(0f).setStartDelay(0).setDuration(140).withEndAction { v.visibility = GONE; v.alpha = 1f }.start()
                    } else {
                        v.animate().scaleX(0f).scaleY(0f).setStartDelay(0).setDuration(160).withEndAction { v.visibility = GONE }.start()
                    }
                } else {
                    v.visibility = GONE
                }
            }
        }
        if (!on) dimBadge?.visibility = GONE
        if (on && !placeholder && Prefs.animations(context)) startJiggle() else stopJiggle()
    }

    /** A gentle wobble; bigger things wobble less, each slightly out of step. */
    private fun startJiggle() {
        if (jiggle != null) return
        val w = width.takeIf { it > 0 } ?: dp(120)
        val deg = (dpf(70f) / w * 1.6f).coerceIn(0.35f, 1.5f)
        jiggle = ObjectAnimator.ofFloat(this, View.ROTATION, -deg, deg).apply {
            duration = (230 + (itemId.hashCode() and 0x3F)).toLong()
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            currentPlayTime = (itemId.hashCode() and 0xFF).toLong()
            start()
        }
    }

    private fun stopJiggle() {
        jiggle?.cancel()
        jiggle = null
        if (rotation != 0f) animate().rotation(0f).setDuration(160).start()
    }

    /**
     * In edit mode the cell takes every touch (its content shouldn't open).
     * Otherwise it watches for a long-press, which starts edit mode; keep
     * holding and moving and you're straight into dragging, like iOS.
     */
    /** Something inside (the music wave being dragged) has the touch: no long-press edit. */
    override fun cancelLongPress() {
        super.cancelLongPress()
        removeCallbacks(longPress)
    }

    /**
     * Something inside took the touch for itself: a widget's list scrolling
     * (Samsung's Reminders, a to-do list), a slider. That's never a hold, so
     * no edit mode. (The cell stops seeing the finger move once a list takes
     * over, which is why scrolling a list used to drop you into editing.)
     */
    override fun requestDisallowInterceptTouchEvent(disallow: Boolean) {
        if (disallow) removeCallbacks(longPress)
        super.requestDisallowInterceptTouchEvent(disallow)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (placeholder) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                dragging = false
                if (!editor.editing && longPressEdits) postDelayed(longPress, Prefs.holdToEdit(context))
            }
            MotionEvent.ACTION_MOVE -> if (hypot(e.rawX - downX, e.rawY - downY) > slop * 2.5f) removeCallbacks(longPress)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(longPress)
        }
        if (editor.editing && e.actionMasked != MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        return editor.editing
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editor.editing || placeholder) return super.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(true)
                val edge = if (!hit(minus, e) && !hit(sizePill, e)) resizeEdgeAt(e.x, e.y) else 0
                if (edge != 0 && editor.startResize(this, edge, e.rawX, e.rawY)) {
                    return true
                }
                animate().scaleX(1.03f).scaleY(1.03f).setDuration(120).start()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && hypot(e.rawX - downX, e.rawY - downY) > slop) {
                    dragging = true
                    val x = e.rawX
                    val y = e.rawY
                    // Lift it on the next frame (not in the middle of this touch).
                    editor.willDrag(x, y)
                    post { editor.startDrag(this, x, y) }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) {
                    animate().scaleX(1f).scaleY(1f).setDuration(160).start()
                    when {
                        hit(minus, e) -> {
                            performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                            onRemove?.invoke()
                        }
                        hit(sizePill, e) -> {
                            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                            onSize?.invoke()
                        }
                        else -> onEditTap?.invoke()
                    }
                }
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                // Lifting the cell cancels its own touch; the editor carries on.
                if (!editor.isFloating(this)) animate().scaleX(1f).scaleY(1f).setDuration(160).start()
                dragging = false
            }
        }
        return true
    }

    private fun hit(v: View?, e: MotionEvent): Boolean {
        if (v == null || v.visibility != VISIBLE) return false
        val pad = dp(10)
        return e.x >= v.left - pad && e.x <= v.right + pad && e.y >= v.top - pad && e.y <= v.bottom + pad
    }
}

/**
 * Runs edit mode: which cells exist, the jiggle, and dragging. The dragged
 * cell is lifted into an overlay above everything (still live: glass keeps
 * bending the picture under it) and an empty slot keeps its place. As the
 * finger passes over another item the host reorders, and every cell glides
 * from where it was to where it now is.
 */
class Editor(private val host: Host) {
    interface Host {
        /** The full-screen layer the dragged item floats in. */
        val overlay: FrameLayout
        /** Rebuild a zone; the item being dragged is drawn as an empty slot. */
        fun rebuildZone(zone: String)
        /** Put [id] where [targetId] is (in the same zone). */
        fun moveItem(zone: String, id: String, targetId: String)
        /** The scroller that holds this zone, for scrolling while dragging near an edge. */
        fun scrollerFor(zone: String): ScrollView?
        fun onEditingChanged(on: Boolean)

        /**
         * Free placement on the home grid ("home" zone): the dragged item's
         * top-left on screen and the finger, so the host can show where it
         * would land and turn the page at the screen's edge.
         */
        fun homeHover(id: String, left: Float, top: Float, fingerX: Float, fingerY: Float)

        /** Commit the drop; returns where (on screen) the item now sits, or null to just rebuild. */
        fun homeDrop(id: String): IntArray?

        /** Begin real-time edge/corner resizing on [cell]. */
        fun homeResizeStart(cell: Cell): Boolean = false

        /** Update live pixel bounds and preview grid snapping while resizing [cell]. */
        fun homeResizeUpdate(cell: Cell, edges: Int, rawDx: Float, rawDy: Float) {}

        /** Finish resizing [cell], springing it into its snapped grid spot and persisting. */
        fun homeResizeEnd(cell: Cell) {}
    }

    var editing = false
        private set
    /** The id being dragged (its zone draws a slot for it), or null. */
    var draggingId: String? = null
        private set
    var draggingZone: String? = null
        private set
    /** The last item dropped (so the host can show its page). */
    var lastDropped: String? = null
        private set

    private val cells = ArrayList<Cell>()
    private var floating: Cell? = null
    private var pendingUp = false
    private var resizingCell: Cell? = null
    private var resizeEdges = 0
    private var resizeStartX = 0f
    private var resizeStartY = 0f

    fun isFloating(c: Cell) = floating === c
    val isResizing: Boolean get() = resizingCell != null

    /** Re-run the hover check without the finger moving (e.g. after the page turned). */
    fun rehover() {
        val c = floating ?: return
        if (draggingZone == "home") host.homeHover(c.itemId, lastX - grabX, lastY - grabY, lastX, lastY)
    }
    val isDragging: Boolean get() = floating != null || pendingDrag || resizingCell != null
    private var pendingDrag = false

    fun startResize(c: Cell, edges: Int, rawX: Float, rawY: Float): Boolean {
        if (!editing || floating != null || resizingCell != null || c.zone != "home") return false
        if (!host.homeResizeStart(c)) return false
        resizingCell = c
        resizeEdges = edges
        resizeStartX = rawX
        resizeStartY = rawY
        lastX = rawX
        lastY = rawY
        c.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        return true
    }

    /** Asked to lift (the lift happens next frame); the root routes touches to us from now on. */
    fun willDrag(rawX: Float, rawY: Float) {
        pendingDrag = true
        pendingUp = false
        lastX = rawX
        lastY = rawY
    }

    /** The root sends every touch here while something is being dragged or resized. */
    fun onTouch(e: MotionEvent) {
        val rc = resizingCell
        if (rc != null) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    lastX = e.rawX
                    lastY = e.rawY
                    host.homeResizeUpdate(rc, resizeEdges, e.rawX - resizeStartX, e.rawY - resizeStartY)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    resizingCell = null
                    resizeEdges = 0
                    host.homeResizeEnd(rc)
                }
            }
            return
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                lastX = e.rawX
                lastY = e.rawY
                if (floating != null) dragTo(e.rawX, e.rawY)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (floating != null) drop() else pendingUp = true
                pendingDrag = false
            }
        }
    }
    private var grabX = 0f
    private var grabY = 0f
    private var lastSwap = 0L
    private var lastX = 0f
    private var lastY = 0f
    private val autoScroll = object : Runnable {
        override fun run() {
            val zone = draggingZone ?: return
            val sv = host.scrollerFor(zone) ?: return
            val loc = IntArray(2)
            sv.getLocationOnScreen(loc)
            val edge = sv.dpf(90f)
            val dy = when {
                lastY < loc[1] + edge -> -(sv.dpf(14f))
                lastY > loc[1] + sv.height - edge -> sv.dpf(14f)
                else -> 0f
            }
            if (dy != 0f && sv.canScrollVertically(if (dy > 0) 1 else -1)) {
                sv.scrollBy(0, dy.toInt())
                findTarget()
            }
            sv.postOnAnimation(this)
        }
    }

    fun register(c: Cell) {
        cells.removeAll { it.wasAttached && !it.isAttachedToWindow && it.parent == null && it !== floating }
        cells += c
    }

    private fun live(zone: String) = cells.filter { it.zone == zone && it.isAttachedToWindow && it !== floating }

    fun enter() {
        if (editing) return
        editing = true
        for (c in cells.filter { it.isAttachedToWindow }) c.setEditing(true)
        host.onEditingChanged(true)
    }

    fun exit() {
        if (!editing) return
        resizingCell?.let { rc ->
            resizingCell = null
            resizeEdges = 0
            host.homeResizeEnd(rc)
        }
        pendingDrag = false
        pendingUp = false
        if (floating != null) drop()
        editing = false
        for (c in cells.filter { it.isAttachedToWindow }) c.setEditing(false)
        host.onEditingChanged(false)
    }

    // ----- dragging -----

    /** Lifts [c] under the finger; [centred] = hold it by its middle (a new item dragged in from elsewhere). */
    fun startDrag(c: Cell, rawX: Float, rawY: Float, centred: Boolean = false) {
        pendingDrag = false
        if (floating != null || !editing) return
        if (pendingUp) {
            // The finger lifted before we got going.
            pendingUp = false
            c.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            return
        }
        val parent = c.parent as? ViewGroup ?: return
        c.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        val loc = IntArray(2)
        c.getLocationOnScreen(loc)
        val oloc = IntArray(2)
        host.overlay.getLocationOnScreen(oloc)
        val w = c.width
        val h = c.height
        val idx = parent.indexOfChild(c)
        val lp = c.layoutParams
        parent.removeViewAt(idx)
        draggingId = c.itemId
        draggingZone = c.zone
        floating = c
        // In a row (the dock) leave an empty slot where it was; the home grid
        // shows an outline where it will land instead.
        if (c.zone != "home") {
            val slot = Cell(c.context, this, c.zone, c.itemId, null)
            parent.addView(slot, idx, lp)
        }
        // Lift the real thing above everything.
        c.rotation = 0f
        host.overlay.addView(c, FrameLayout.LayoutParams(w, h))
        c.translationX = (loc[0] - oloc[0]).toFloat()
        c.translationY = (loc[1] - oloc[1]).toFloat()
        c.elevation = c.dpf(16f)
        c.animate().scaleX(1.06f).scaleY(1.06f).alpha(0.96f).setDuration(160).start()
        grabX = if (centred) w / 2f else rawX - loc[0]
        grabY = if (centred) h / 2f else rawY - loc[1]
        prevMoveX = lastX
        prevMoveAt = android.os.SystemClock.uptimeMillis()
        dragTo(lastX, lastY)
        host.scrollerFor(c.zone)?.postOnAnimation(autoScroll)
    }

    private var prevMoveX = 0f
    private var prevMoveAt = 0L

    fun dragTo(rawX: Float, rawY: Float) {
        val c = floating ?: return
        val now = android.os.SystemClock.uptimeMillis()
        val dt = (now - prevMoveAt).coerceAtLeast(8L)
        val vx = (rawX - prevMoveX) / dt
        prevMoveX = rawX
        prevMoveAt = now
        lastX = rawX
        lastY = rawY
        val oloc = IntArray(2)
        host.overlay.getLocationOnScreen(oloc)
        c.translationX = rawX - grabX - oloc[0]
        c.translationY = rawY - grabY - oloc[1]
        // Subtle physical tilt while dragging sideways.
        if (Prefs.animations(c.context)) {
            val tilt = (vx * 2.8f).coerceIn(-5.5f, 5.5f)
            c.rotation = c.rotation + (tilt - c.rotation) * 0.35f
        }
        findTarget()
    }

    /** Whichever item's centre is closest to the dragged item's centre (and close enough) takes its place. */
    private fun findTarget() {
        val c = floating ?: return
        val zone = draggingZone ?: return
        if (zone == "home") {
            host.homeHover(c.itemId, lastX - grabX, lastY - grabY, lastX, lastY)
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastSwap < 110) return
        val cx = lastX - grabX + c.width / 2f
        val cy = lastY - grabY + c.height / 2f
        var best: Cell? = null
        var bestD = Float.MAX_VALUE
        val loc = IntArray(2)
        for (o in live(zone)) {
            if (o.itemId == draggingId) continue
            o.getLocationOnScreen(loc)
            val ox = loc[0] + o.width / 2f
            val oy = loc[1] + o.height / 2f
            // Inside the other item's middle area.
            if (abs(cx - ox) > o.width * 0.42f || abs(cy - oy) > o.height * 0.42f) continue
            val d = hypot(cx - ox, cy - oy)
            if (d < bestD) {
                bestD = d
                best = o
            }
        }
        val target = best ?: return
        lastSwap = now
        val before = positions(zone)
        host.moveItem(zone, c.itemId, target.itemId)
        host.rebuildZone(zone)
        glide(zone, before)
        c.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    }

    fun drop() {
        val c = floating ?: return
        val zone = draggingZone ?: return
        host.scrollerFor(zone)?.removeCallbacks(autoScroll)
        val slot = live(zone).firstOrNull { it.placeholder && it.itemId == c.itemId }
        val target: IntArray? = if (zone == "home") host.homeDrop(c.itemId) else slot?.let { s -> IntArray(2).also { s.getLocationOnScreen(it) } }
        val loc = IntArray(2)
        val oloc = IntArray(2)
        host.overlay.getLocationOnScreen(oloc)
        lastDropped = c.itemId
        val finish = {
            host.overlay.removeView(c)
            floating = null
            draggingId = null
            draggingZone = null
            cells.remove(c)
            host.rebuildZone(zone)
        }
        if (target == null) {
            finish()
            return
        }
        loc[0] = target[0]
        loc[1] = target[1]
        c.animate().cancel()
        c.animate()
            .translationX((loc[0] - oloc[0]).toFloat())
            .translationY((loc[1] - oloc[1]).toFloat())
            .rotation(0f)
            .scaleX(1f).scaleY(1f).alpha(1f)
            .setInterpolator(Spring(0.32f))
            .setDuration(300)
            .withEndAction { finish() }
            .start()
    }

    /** Remember where each item is on screen, before a change. */
    fun positions(zone: String): Map<String, IntArray> {
        val m = HashMap<String, IntArray>()
        for (o in live(zone)) {
            val loc = IntArray(2)
            o.getLocationOnScreen(loc)
            m[o.itemId] = loc
        }
        return m
    }

    /** After a change, slide every item from where it was to where it now is. */
    fun glide(zone: String, before: Map<String, IntArray>) {
        val any = live(zone).firstOrNull() ?: host.overlay
        val vto = any.viewTreeObserver
        vto.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (vto.isAlive) vto.removeOnPreDrawListener(this) else if (any.viewTreeObserver.isAlive) any.viewTreeObserver.removeOnPreDrawListener(this)
                val loc = IntArray(2)
                for (o in live(zone)) {
                    val old = before[o.itemId] ?: continue
                    o.getLocationOnScreen(loc)
                    val dx = (old[0] - loc[0]).toFloat()
                    val dy = (old[1] - loc[1]).toFloat()
                    if (dx == 0f && dy == 0f) continue
                    o.translationX = dx
                    o.translationY = dy
                    o.animate().translationX(0f).translationY(0f)
                        .setInterpolator(Spring(0f))
                        .setDuration(380).start()
                }
                return true
            }
        })
    }
}
