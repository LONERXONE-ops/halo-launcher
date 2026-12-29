package com.lonerxone.halo.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Where everything on the home screen lives: a grid of 4 columns per page,
 * like iOS and One UI. Each item has a page, a cell and a size in cells, so
 * you can put anything anywhere and leave gaps where you want them.
 *
 * Items: "clock", "music", "w:<id>" (Halo widgets), "aw:<appWidgetId>"
 * (Android widgets).
 */
object HomeLayout {
    const val COLS = 4

    class Item(val id: String, var page: Int, var col: Int, var row: Int, var sx: Int, var sy: Int) {
        fun copy() = Item(id, page, col, row, sx, sy)
        fun overlaps(o: Item) = page == o.page && col < o.col + o.sx && o.col < col + sx && row < o.row + o.sy && o.row < row + sy
    }

    private const val KEY = "home_layout"
    /** Rows per page; set from the real screen by the launcher. */
    var rows = 7
        private set
    private var items: MutableList<Item>? = null

    /** Rows that fit the screen (estimated until the launcher measures it). */
    fun estimateRows(c: Context): Int {
        val dm = c.resources.displayMetrics
        val wDp = dm.widthPixels / dm.density
        val hDp = dm.heightPixels / dm.density
        val cell = (wDp - 32f) / COLS
        // Status bar, top padding, dots, the dock and its gap, the gesture bar.
        val avail = hDp + 48f - (40f + 16f + 26f + 96f + 48f)
        return (avail / cell).toInt().coerceIn(5, 9)
    }

    private var measured = false

    fun setRows(c: Context, r: Int) {
        if (r < 4 || (measured && r == rows)) return
        measured = true
        rows = r
        all(c) // make sure loaded
        normalize(c)
    }

    fun all(c: Context): MutableList<Item> {
        items?.let { return it }
        if (!measured) rows = estimateRows(c)
        val raw = Prefs.get(c).getString(KEY, null)
        val list = if (raw == null) defaults(c) else parse(raw)
        items = list
        if (raw == null) save(c)
        upgrade(c)
        normalize(c)
        return list
    }

    fun get(c: Context, id: String): Item? = all(c).firstOrNull { it.id == id }

    fun has(c: Context, id: String) = get(c, id) != null

    fun pages(c: Context): Int = max(2, (all(c).maxOfOrNull { it.page } ?: 0) + 1)

    fun save(c: Context) {
        val list = items ?: return
        Prefs.get(c).edit().putString(KEY, list.joinToString("|") { "${it.id}@${it.page},${it.col},${it.row},${it.sx},${it.sy}" }).apply()
    }

    private fun parse(raw: String): MutableList<Item> = raw.split('|').mapNotNull { e ->
        val at = e.indexOf('@')
        if (at <= 0) return@mapNotNull null
        val n = e.substring(at + 1).split(',').mapNotNull { it.toIntOrNull() }
        if (n.size != 5) null else Item(e.substring(0, at), n[0], n[1], n[2], n[3], n[4])
    }.distinctBy { it.id }.toMutableList()

    /** Widget size names → cells: Small 2x2, Medium 4x2, Large 4x4. */
    fun spansFor(size: Int): Pair<Int, Int> = when (size) {
        HomeWidgets.LARGE -> 4 to 4
        HomeWidgets.MEDIUM -> 4 to 2
        else -> 2 to 2
    }

    fun sizeOf(it: Item): Int = when {
        it.sx >= 3 && it.sy >= 3 -> HomeWidgets.LARGE
        it.sx >= 3 || (it.sx >= 2 && it.sy == 1) -> HomeWidgets.MEDIUM
        else -> HomeWidgets.SMALL
    }

    /** Min/max grid spans (minSx, minSy, maxSx, maxSy) allowed for real-time edge/corner resizing. */
    fun sizeBounds(id: String): IntArray = when {
        id == "clock" -> intArrayOf(2, 2, COLS, 4)
        id == "date" || id == "wx" -> intArrayOf(1, 1, COLS, 3)
        id.startsWith("app:") -> intArrayOf(1, 1, 1, 1)
        id.startsWith("folder:") -> intArrayOf(1, 1, COLS, 4)
        id.startsWith("aw:") -> intArrayOf(1, 1, COLS, rows.coerceAtLeast(1))
        id.startsWith("stack:") -> intArrayOf(2, 2, COLS, 4)
        id == "w:music" || id == "w:weather" || id == "w:agenda" || id == "w:screen" || id == "w:timer" || id == "w:month" ->
            intArrayOf(2, 2, COLS, 4)
        id.startsWith("w:") -> intArrayOf(2, 1, COLS, 4)
        else -> intArrayOf(1, 1, COLS, 4)
    }

    fun isResizable(id: String): Boolean {
        val b = sizeBounds(id)
        return b[2] > b[0] || b[3] > b[1]
    }

    /** First layout (and the move from older versions): clock up top and music at the bottom of page 1, widgets on page 2. */
    private fun defaults(c: Context): MutableList<Item> {
        val p = Prefs.get(c)
        val list = mutableListOf<Item>()
        items = list
        list += Item("clock", 0, 0, 0, 2, 2)
        list += Item("date", 0, 2, 0, 2, 1)
        list += Item("wx", 0, 2, 1, 2, 1)
        if (!p.getBoolean(Prefs.MUSIC_OFF, false)) list += Item("w:music", 0, 0, rows - 2, 4, 2)
        for (id in HomeWidgets.order(c)) {
            if (!Prefs.widgetOnLegacy(c, id)) continue
            val (sx, sy) = spansFor(p.getInt("wsize_$id", HomeWidgets.spec(id).defaultSize))
            place(c, Item("w:$id", 1, 0, 0, sx, sy), preferPage = 1)
        }
        for (idStr in Prefs.list(c, Prefs.WIDGETS)) {
            val hDp = p.getInt("wh_$idStr", 180)
            place(c, Item("aw:$idStr", 1, 0, 0, 4, awRows(c, hDp)), preferPage = 1)
        }
        return list
    }

    fun awRows(c: Context, hDp: Int): Int {
        val dm = c.resources.displayMetrics
        val cellDp = (dm.widthPixels / dm.density - 32f) / COLS
        return (hDp / cellDp).roundToInt().coerceIn(1, 4)
    }

    /**
     * Older layouts had the date and weather inside the clock (4 wide).
     * Now they're their own items: shrink the clock and put them beside it.
     */
    private fun upgrade(c: Context) {
        val p = Prefs.get(c)
        // The music player became a widget like the others.
        items?.let { list ->
            val i = list.indexOfFirst { it.id == "music" }
            if (i >= 0) {
                val o = list[i]
                list[i] = Item("w:music", o.page, o.col, o.row, o.sx, o.sy)
                save(c)
            }
        }
        if (p.getBoolean("layout_v2", false)) return
        val list = items ?: return
        val clock = list.firstOrNull { it.id == "clock" }
        if (clock != null && list.none { it.id == "date" }) {
            if (clock.sx == 4) clock.sx = 2
            place(c, Item("date", clock.page, 2, clock.row, 2, 1), clock.page, 2 to clock.row)
            place(c, Item("wx", clock.page, 2, clock.row + 1, 2, 1), clock.page, 2 to clock.row + 1)
        }
        p.edit().putBoolean("layout_v2", true).apply()
        save(c)
    }

    /** Pull anything that no longer fits (fewer rows) back onto the grid. */
    private fun normalize(c: Context) {
        val list = items ?: return
        val bad = ArrayList<Item>()
        for (i in list.indices) {
            val it = list[i]
            var invalid = it.row + it.sy > rows || it.col + it.sx > COLS || it.col < 0 || it.row < 0
            if (!invalid) {
                for (j in 0 until i) {
                    if (list[j].overlaps(it)) {
                        invalid = true
                        break
                    }
                }
            }
            if (invalid) bad += it
        }
        if (bad.isEmpty()) return
        list.removeAll(bad)
        for (b in bad) {
            b.sy = b.sy.coerceAtMost(rows)
            place(c, b, preferPage = b.page, near = b.col to b.row.coerceAtMost(rows - b.sy))
        }
        save(c)
    }

    fun fits(c: Context, page: Int, col: Int, row: Int, sx: Int, sy: Int, ignore: String?): Boolean {
        if (col < 0 || row < 0 || col + sx > COLS || row + sy > rows) return false
        val probe = Item("", page, col, row, sx, sy)
        return all(c).none { it.id != ignore && it.overlaps(probe) }
    }

    /** The free spot on [page] closest to (col, row), or null if the page is full. */
    fun nearestFree(c: Context, page: Int, col: Int, row: Int, sx: Int, sy: Int, ignore: String?): Pair<Int, Int>? {
        var best: Pair<Int, Int>? = null
        var bestD = Float.MAX_VALUE
        for (r in 0..rows - sy) for (cc in 0..COLS - sx) {
            if (!fits(c, page, cc, r, sx, sy, ignore)) continue
            val d = abs(cc - col) * 1.2f + abs(r - row).toFloat()
            if (d < bestD) {
                bestD = d
                best = cc to r
            }
        }
        return best
    }

    /** Adds [it] at the nearest free spot, on [preferPage] or the next page with room. */
    fun place(c: Context, it: Item, preferPage: Int, near: Pair<Int, Int> = 0 to 0) {
        val list = all(c)
        list.removeAll { o -> o.id == it.id }
        var page = preferPage.coerceAtLeast(0)
        while (true) {
            val spot = nearestFree(c, page, near.first, near.second, it.sx, it.sy, it.id)
            if (spot != null) {
                it.page = page
                it.col = spot.first
                it.row = spot.second
                list += it
                return
            }
            page++
            if (page > 20) return
        }
    }

    fun add(c: Context, id: String, sx: Int, sy: Int, preferPage: Int) {
        place(c, Item(id, preferPage, 0, 0, sx, sy), preferPage)
        save(c)
    }

    fun remove(c: Context, id: String) {
        all(c).removeAll { it.id == id }
        compactPages(c)
        save(c)
    }

    /** Resize in place if there's room, else move to the nearest place that fits. */
    fun resize(c: Context, id: String, sx: Int, sy: Int) {
        val it = get(c, id) ?: return
        val b = sizeBounds(id)
        val nsx = sx.coerceIn(b[0].coerceAtMost(COLS), b[2].coerceAtMost(COLS))
        val nsy = sy.coerceIn(b[1].coerceAtMost(rows), b[3].coerceAtMost(rows))
        val col = it.col.coerceIn(0, (COLS - nsx).coerceAtLeast(0))
        val row = it.row.coerceIn(0, (rows - nsy).coerceAtLeast(0))
        if (fits(c, it.page, col, row, nsx, nsy, id)) {
            it.col = col
            it.row = row
            it.sx = nsx
            it.sy = nsy
        } else {
            val moved = it.copy().apply {
                this.sx = nsx
                this.sy = nsy
            }
            place(c, moved, it.page, col to row)
        }
        save(c)
    }

    /**
     * Pure grid reflow solver: tries placing [moved] (with its desired page/col/row/sx/sy)
     * inside [base], pushing colliding items smoothly to the nearest open spot on that
     * page along the push direction. Returns the full solved item list, or null if the
     * page cannot fit everything. Never mutates [base] or persists prefs.
     */
    fun solveMove(base: List<Item>, moved: Item): List<Item>? {
        if (moved.col < 0 || moved.row < 0 || moved.col + moved.sx > COLS || moved.row + moved.sy > rows) return null
        val placed = ArrayList<Item>(base.size)
        val target = moved.copy()
        placed += target
        val others = base.filter { it.id != moved.id }.map { it.copy() }
        val stay = ArrayList<Item>()
        val pushed = ArrayList<Item>()
        for (o in others) {
            if (o.overlaps(target)) pushed += o else stay += o
        }
        placed.addAll(stay)
        // Larger colliding items are relocated first so smaller icons tuck cleanly around them.
        pushed.sortByDescending { it.sx * it.sy }
        val mcx = target.col + target.sx / 2f
        val mcy = target.row + target.sy / 2f
        for (p in pushed) {
            val ocx = p.col + p.sx / 2f
            val ocy = p.row + p.sy / 2f
            val prefDx = ocx - mcx
            val prefDy = ocy - mcy
            var bestCol = -1
            var bestRow = -1
            var bestScore = Float.MAX_VALUE
            for (r in 0..(rows - p.sy)) {
                for (cc in 0..(COLS - p.sx)) {
                    val probe = Item(p.id, target.page, cc, r, p.sx, p.sy)
                    if (placed.any { it.overlaps(probe) }) continue
                    val dist = abs(cc - p.col) * 1.15f + abs(r - p.row) * 1.0f
                    // Slight bias toward pushing items away from the moved item's center.
                    val dot = (cc + p.sx / 2f - ocx) * prefDx + (r + p.sy / 2f - ocy) * prefDy
                    val score = dist - if (dot > 0f) 0.35f else 0f
                    if (score < bestScore) {
                        bestScore = score
                        bestCol = cc
                        bestRow = r
                    }
                }
            }
            if (bestCol < 0) return null
            p.page = target.page
            p.col = bestCol
            p.row = bestRow
            placed += p
        }
        return placed
    }

    /** Commits a solved layout snapshot produced by [solveMove]. */
    fun applySolved(c: Context, solved: List<Item>) {
        items = solved.map { it.copy() }.toMutableList()
        compactPages(c)
        save(c)
    }

    /** Commits an exact resize target (optionally replacing with solved reflow). */
    fun resizeAt(c: Context, id: String, page: Int, col: Int, row: Int, sx: Int, sy: Int, solved: List<Item>? = null) {
        if (solved != null) {
            applySolved(c, solved)
            return
        }
        val it = get(c, id) ?: return
        it.page = page
        it.col = col.coerceIn(0, (COLS - sx).coerceAtLeast(0))
        it.row = row.coerceIn(0, (rows - sy).coerceAtLeast(0))
        it.sx = sx.coerceIn(1, COLS)
        it.sy = sy.coerceIn(1, rows)
        save(c)
    }

    /** Gives an item a new id in the same place (an app becoming a folder, a widget a stack). */
    fun swapId(c: Context, old: String, new: String, sx: Int? = null, sy: Int? = null) {
        val list = all(c)
        val i = list.indexOfFirst { it.id == old }
        if (i < 0) return
        val o = list[i]
        list[i] = Item(new, o.page, o.col, o.row, sx ?: o.sx, sy ?: o.sy)
        save(c)
    }

    /** Drop the cached layout (after a restore). */
    fun forget() {
        items = null
    }

    fun moveTo(c: Context, id: String, page: Int, col: Int, row: Int) {
        val it = get(c, id) ?: return
        it.page = page
        it.col = col
        it.row = row
        compactPages(c)
        save(c)
    }

    /** Drop empty pages past page 2, so there are no blank pages in the middle. */
    private fun compactPages(c: Context) {
        val list = all(c)
        val used = list.map { it.page }.toSortedSet()
        var next = 0
        val remap = HashMap<Int, Int>()
        for (p in 0..(used.maxOrNull() ?: 0)) {
            if (p in used || p < 2) {
                remap[p] = next++
            }
        }
        for (it in list) it.page = remap[it.page] ?: it.page
    }
}

/**
 * One home page: lays its children out on the grid by their HomeLayout cell,
 * with even gaps. In edit mode it also draws faint cell dots and, while
 * dragging, an outline where the item will land.
 */
class HomeGrid(context: Context, val page: Int) : ViewGroup(context) {
    class LP(var col: Int, var row: Int, var sx: Int, var sy: Int) : ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)

    private val gap = dpf(12f)
    var showDots = false
        set(v) {
            field = v
            invalidate()
        }
    /** Where the dragged item would land (cells), or null. */
    var preview: IntArray? = null
        set(v) {
            field = v
            invalidate()
        }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 255, 255, 255) }
    private val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(2f)
        color = Color.argb(200, 255, 255, 255)
        pathEffect = DashPathEffect(floatArrayOf(dpf(8f), dpf(6f)), 0f)
    }
    private val previewFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(34, 255, 255, 255) }
    /** True when the drop will put the item into another (a folder or a stack). */
    var merging = false
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }
    /** True when a live resize preview cannot fit on the page. */
    var invalidDrop = false
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }
    /** Corner radius for the live preview outline (smaller rounded square for 1x1 icons). */
    var previewRadius = dpf(26f)
    private val mergeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 255, 255, 255) }
    private val mergeRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
    }
    private val invalidFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(42, 255, 59, 48) }
    private val invalidRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(2f)
        color = Color.argb(220, 255, 69, 58)
        pathEffect = DashPathEffect(floatArrayOf(dpf(8f), dpf(6f)), 0f)
    }
    private val r = RectF()
    private val shownPreview = RectF()
    private var previewActive = false
    private var previewAnim: android.animation.ValueAnimator? = null

    /** Smoothly glides the drop/resize preview outline to [target], or hides when null. */
    fun setPreviewSmooth(target: IntArray?, radius: Float = dpf(26f)) {
        previewRadius = radius
        if (target == null) {
            previewAnim?.cancel()
            previewActive = false
            preview = null
            invalidate()
            return
        }
        val prev = preview
        preview = target
        val dest = RectF()
        rectOf(target[0], target[1], target[2], target[3], dest)
        if (!previewActive || prev == null || !Prefs.animations(context)) {
            previewAnim?.cancel()
            shownPreview.set(dest)
            previewActive = true
            invalidate()
            return
        }
        if (prev.contentEquals(target)) {
            invalidate()
            return
        }
        val from = RectF(shownPreview)
        previewAnim?.cancel()
        previewAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 160L
            interpolator = android.view.animation.DecelerateInterpolator(2.2f)
            addUpdateListener {
                val f = it.animatedValue as Float
                shownPreview.set(
                    from.left + (dest.left - from.left) * f,
                    from.top + (dest.top - from.top) * f,
                    from.right + (dest.right - from.right) * f,
                    from.bottom + (dest.bottom - from.bottom) * f,
                )
                invalidate()
            }
            start()
        }
    }

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
    }

    fun cellW() = ((width - paddingLeft - paddingRight).toFloat() / HomeLayout.COLS).coerceAtLeast(1f)
    fun cellH() = ((height - paddingTop - paddingBottom).toFloat() / HomeLayout.rows).coerceAtLeast(1f)

    /** The cell under a point in this view's coordinates. */
    fun cellAt(x: Float, y: Float): Pair<Int, Int> =
        ((x - paddingLeft) / cellW()).toInt() to ((y - paddingTop) / cellH()).toInt()

    fun rectOf(col: Int, row: Int, sx: Int, sy: Int, out: RectF): RectF {
        val cw = cellW()
        val ch = cellH()
        out.set(
            paddingLeft + col * cw + gap / 2f,
            paddingTop + row * ch + gap / 2f,
            paddingLeft + (col + sx) * cw - gap / 2f,
            paddingTop + (row + sy) * ch - gap / 2f,
        )
        return out
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val cw = (w - paddingLeft - paddingRight).toFloat() / HomeLayout.COLS
        val ch = (h - paddingTop - paddingBottom).toFloat() / HomeLayout.rows
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            val lp = v.layoutParams as? LP ?: continue
            v.measure(
                MeasureSpec.makeMeasureSpec((lp.sx * cw - gap).toInt().coerceAtLeast(0), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec((lp.sy * ch - gap).toInt().coerceAtLeast(0), MeasureSpec.EXACTLY),
            )
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, rr: Int, b: Int) {
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            val lp = v.layoutParams as? LP ?: continue
            rectOf(lp.col, lp.row, lp.sx, lp.sy, r)
            v.layout(r.left.roundToInt(), r.top.roundToInt(), r.left.roundToInt() + v.measuredWidth, r.top.roundToInt() + v.measuredHeight)
        }
    }

    override fun onDetachedFromWindow() {
        previewAnim?.cancel()
        previewAnim = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (showDots) {
            val cw = cellW()
            val ch = cellH()
            for (row in 1 until HomeLayout.rows) for (col in 1 until HomeLayout.COLS) {
                canvas.drawCircle(paddingLeft + col * cw, paddingTop + row * ch, dpf(1.6f), dotPaint)
            }
        }
        preview?.let { p ->
            if (previewActive && !shownPreview.isEmpty) r.set(shownPreview) else rectOf(p[0], p[1], p[2], p[3], r)
            when {
                merging -> {
                    r.inset(-dpf(4f), -dpf(4f))
                    mergeRim.strokeWidth = dpf(2.5f)
                    canvas.drawRoundRect(r, previewRadius, previewRadius, mergeFill)
                    canvas.drawRoundRect(r, previewRadius, previewRadius, mergeRim)
                }
                invalidDrop -> {
                    canvas.drawRoundRect(r, previewRadius, previewRadius, invalidFill)
                    canvas.drawRoundRect(r, previewRadius, previewRadius, invalidRim)
                }
                else -> {
                    canvas.drawRoundRect(r, previewRadius, previewRadius, previewFill)
                    canvas.drawRoundRect(r, previewRadius, previewRadius, previewPaint)
                }
            }
        }
    }
}
