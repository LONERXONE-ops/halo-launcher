package com.lonerxone.halo.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.os.BatteryManager
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Date

/**
 * Halo Launcher's own widgets, built on Apple's widget rules: one idea each,
 * live information, 16dp margins, one big number (dot matrix) and everything
 * else small, opaque greys for hierarchy, red only where it means something.
 *
 * Every widget comes in three sizes, like iOS: Small (a square), Medium
 * (full width, one row high) and Large (full width, two rows high). Bigger
 * sizes show more, not just the same thing larger.
 */
interface WidgetActions {
    fun askPermission(permission: String)
    fun openSettingsPage(page: String)
    fun openCalendar()
    fun editNote()
    fun refreshWeather()
    fun openUsageAccess()
    fun launchPackage(pkg: String, from: View)
    fun pickPhoto()
    /** play_pause / next / prev / open_music, through Halo. */
    fun musicCommand(cmd: String)
}

class WidgetSpec(val id: String, val name: String, val about: String, val defaultSize: Int)

object HomeWidgets {
    const val SMALL = 0
    const val MEDIUM = 1
    const val LARGE = 2
    val SIZE_NAMES = listOf("Small", "Medium", "Large")

    val ALL = listOf(
        WidgetSpec("music", "Music", "What's playing in any app (through Halo): cover, controls and progress. Small, wide, or large with a big cover.", MEDIUM),
        WidgetSpec("weather", "Weather", "Now, today's high and low; bigger sizes add the next hours and days.", MEDIUM),
        WidgetSpec("battery", "Battery", "Charge in dots, and time until full while charging.", SMALL),
        WidgetSpec("steps", "Steps", "Today's steps against your goal.", SMALL),
        WidgetSpec("agenda", "Up next", "Today's date and your next events; Large lists the whole day.", MEDIUM),
        WidgetSpec("screen", "Screen time", "Time on your phone today; bigger sizes list your top apps.", SMALL),
        WidgetSpec("note", "Note", "A note to yourself, always in view.", SMALL),
        WidgetSpec("photo", "Photo", "A picture you love, edge to edge (like Nothing's Collector and iOS Photos).", SMALL),
        WidgetSpec("analog", "Clock face", "An analog clock with a sweeping hour and minute hand.", SMALL),
        WidgetSpec("month", "Month", "This month at a glance, today marked in your colour.", SMALL),
        WidgetSpec("countdown", "Countdown", "Days until something you're waiting for. Tap to set it.", SMALL),
        WidgetSpec("storage", "Storage", "How full your phone is.", SMALL),
        WidgetSpec("timer", "Timer", "One tap starts a countdown (like Nothing's Glyph Timer); your clock app rings when it's done.", SMALL),
    )

    fun spec(id: String) = ALL.first { it.id == id }

    fun create(c: Context, id: String, a: WidgetActions): BaseWidget? = when (id) {
        "weather" -> WeatherWidget(c, a)
        "battery" -> BatteryWidget(c, a)
        "steps" -> StepsWidget(c, a)
        "agenda" -> AgendaWidget(c, a)
        "screen" -> ScreenTimeWidget(c, a)
        "note" -> NoteWidget(c, a)
        "photo" -> PhotoWidget(c, a)
        "timer" -> TimerWidget(c, a)
        "music" -> MusicWidget(c, a)
        "analog" -> AnalogWidget(c, a)
        "month" -> MonthWidget(c, a)
        "countdown" -> CountdownWidget(c, a)
        "storage" -> StorageWidget(c, a)
        else -> null
    }?.also { it.size = sizeOf(c, id) }

    fun sizeOf(c: Context, id: String): Int = HomeLayout.get(c, "w:$id")?.let { HomeLayout.sizeOf(it) } ?: spec(id).defaultSize

    /** Resizes the widget on the home grid (moving it if it no longer fits where it is). */
    fun setSize(c: Context, id: String, size: Int) {
        val (sx, sy) = HomeLayout.spansFor(size.coerceIn(SMALL, LARGE))
        HomeLayout.resize(c, "w:$id", sx, sy)
    }

    /** The user's order (new widgets go at the end). */
    fun order(c: Context): List<String> {
        val saved = Prefs.list(c, Prefs.W_ORDER).filter { id -> ALL.any { it.id == id } }
        return saved + ALL.map { it.id }.filter { it !in saved }
    }

    /** Put [id] where [target] is (dragging in edit mode). */
    fun place(c: Context, id: String, target: String) {
        val o = order(c).toMutableList()
        val j = o.indexOf(target)
        if (j < 0 || !o.remove(id)) return
        o.add(j, id)
        Prefs.setList(c, Prefs.W_ORDER, o)
    }

    fun move(c: Context, id: String, by: Int) {
        val o = order(c).toMutableList()
        val i = o.indexOf(id)
        val j = (i + by).coerceIn(0, o.size - 1)
        if (i < 0 || i == j) return
        o.removeAt(i)
        o.add(j, id)
        Prefs.setList(c, Prefs.W_ORDER, o)
    }
}

/** The shared card: glass or solid, 16dp padding, a small caps title. */
@SuppressLint("ViewConstructor")
abstract class BaseWidget(context: Context, protected val actions: WidgetActions, title: String) : LinearLayout(context) {
    abstract val id: String
    protected val titleView: TextView = context.text(10.5f, Palette.SILVER, caps = true).apply { text = title }
    protected val header = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    /** HomeWidgets.SMALL / MEDIUM / LARGE; changing it redraws the widget for that size. */
    var size = HomeWidgets.SMALL
        set(v) {
            field = v
            sig = null
            refresh()
        }

    protected fun isCompact() = height in 1 until dp(126)
    protected fun isWide() = width >= dp(230)
    protected fun isTall() = height >= dp(245)

    private var lastLayoutBucket = ""

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w <= 0 || h <= 0) return
        val bucket = "${w / dp(56)}x${h / dp(56)}"
        if (bucket != lastLayoutBucket) {
            lastLayoutBucket = bucket
            sig = null
            post { if (isAttachedToWindow) refresh() }
        }
    }

    /**
     * What the widget last drew. Widgets are asked to refresh often (every
     * minute, on steps, on battery); redrawing views each time made them
     * blink and lose taps. Now they rebuild only when what they show changes.
     */
    private var sig: String? = null

    protected fun changed(now: String): Boolean {
        if (now == sig) return false
        sig = now
        return true
    }

    /**
     * A soft wash of colour from the top-left corner (weather sky, charging
     * green), over the glass or tile. 0 = none.
     */
    protected fun wash(color: Int, strength: Int = 80) {
        foreground = if (color == 0) null else android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            intArrayOf(android.graphics.Color.argb(strength, android.graphics.Color.red(color), android.graphics.Color.green(color), android.graphics.Color.blue(color)), android.graphics.Color.TRANSPARENT),
        ).apply { cornerRadius = dpf(26f) }
    }

    /**
     * A soft glow rising from the bottom of the card (charging green, low
     * battery red), gently breathing while [pulse]. 0 = none. The breathing
     * only runs while the widget is on screen.
     */
    private var glowColor = 0
    private var glowDrawable: android.graphics.drawable.GradientDrawable? = null
    private val breathe = android.animation.ValueAnimator.ofFloat(0.55f, 1f).apply {
        duration = 1600L
        repeatCount = android.animation.ValueAnimator.INFINITE
        repeatMode = android.animation.ValueAnimator.REVERSE
        interpolator = android.view.animation.AccelerateDecelerateInterpolator()
        addUpdateListener { glowDrawable?.alpha = (255 * (it.animatedValue as Float)).toInt() }
    }

    protected fun glow(color: Int, pulse: Boolean = true) {
        // Same colour and still showing: nothing to do. (If something else
        // replaced the foreground, put the glow back.)
        if (color == glowColor && (color == 0 || foreground === glowDrawable)) {
            if (color != 0 && pulse && isAttachedToWindow && !breathe.isStarted) breathe.start()
            return
        }
        glowColor = color
        breathe.cancel()
        if (color == 0) {
            foreground = null
            glowDrawable = null
            return
        }
        val g = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(
                android.graphics.Color.argb(120, android.graphics.Color.red(color), android.graphics.Color.green(color), android.graphics.Color.blue(color)),
                android.graphics.Color.argb(36, android.graphics.Color.red(color), android.graphics.Color.green(color), android.graphics.Color.blue(color)),
                android.graphics.Color.TRANSPARENT,
            ),
        ).apply {
            cornerRadius = dpf(26f)
            setStroke(dp(1), android.graphics.Color.argb(110, android.graphics.Color.red(color), android.graphics.Color.green(color), android.graphics.Color.blue(color)))
        }
        glowDrawable = g
        foreground = g
        if (pulse && isAttachedToWindow) breathe.start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (glowDrawable != null && !breathe.isStarted) breathe.start()
    }

    override fun onDetachedFromWindow() {
        breathe.cancel()
        super.onDetachedFromWindow()
    }

    // Out of sight (an app is open over the home screen): the breathing rests.
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) breathe.cancel() else if (glowDrawable != null && !breathe.isStarted) breathe.start()
    }

    /** A small icon before the title. */
    private val headIcon = ImageView(context).apply {
        imageTintList = ColorStateList.valueOf(Palette.SILVER)
        visibility = GONE
    }

    protected fun headerIcon(res: Int, tint: Int = Palette.SILVER) {
        headIcon.setImageResource(res)
        headIcon.imageTintList = ColorStateList.valueOf(tint)
        headIcon.visibility = VISIBLE
    }

    init {
        orientation = VERTICAL
        background = surface(dpf(26f))
        setPadding(dp(16), dp(14), dp(16), dp(14))
        header.addView(headIcon, LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(6) })
        header.addView(titleView, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(header)
        pressable()
    }

    /** Big numbers shrink to fit their line instead of being cut off ("12h 2…"). */
    protected fun fit(tv: TextView) {
        tv.maxLines = 1
        tv.setAutoSizeTextTypeUniformWithConfiguration(14, bigSize().toInt(), 1, android.util.TypedValue.COMPLEX_UNIT_SP)
    }

    abstract fun refresh()

    protected fun bigSize(): Float = when {
        isCompact() -> 30f
        isTall() || size == HomeWidgets.LARGE -> 54f
        isWide() || size == HomeWidgets.MEDIUM -> 44f
        else -> 38f
    }

    protected fun big(): TextView = context.text(38f, Palette.INK).apply {
        typeface = Fonts.dots(context)
        includeFontPadding = false
    }

    protected fun small(color: Int = Palette.SILVER, sp: Float = 11.5f, lines: Int = 2): TextView = context.text(sp, color, lines = lines)

    protected fun spacer(parent: LinearLayout = this) = View(context).also { parent.addView(it, LayoutParams(1, 0, 1f)) }
}

// ---------------------------------------------------------------------------

@SuppressLint("ViewConstructor")
class WeatherWidget(c: Context, a: WidgetActions) : BaseWidget(c, a, "Weather") {
    override val id = "weather"
    private val range = c.text(10.5f, Palette.SILVER, caps = true)
    private val body = LinearLayout(c).apply { orientation = VERTICAL }

    init {
        header.addView(range)
        addView(body, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setOnClickListener {
            if (!Weather.hasPlace(context)) actions.openSettingsPage("weather") else actions.refreshWeather()
        }
        refresh()
    }

    override fun refresh() {
        val w = Weather.now
        val compact = isCompact()
        val wide = isWide()
        val tall = isTall()
        val sig = if (w == null) "none|$size|$compact|$wide|$tall|${Weather.hasPlace(context)}" else
            "$size|$compact|$wide|$tall|${w.temp}|${w.code}|${w.isDay}|${w.city}|" + w.hours.take(5).joinToString { "${it.label}${it.code}${it.temp}" } + "|" + w.days.take(4).joinToString { "${it.dayName}${it.code}${it.max}${it.min}" }
        if (!changed(sig)) return
        wash(if (w == null) 0 else sky(w.code, w.isDay), 88)
        body.removeAllViews()
        spacer(body)
        if (w == null) {
            titleView.text = "Weather"
            range.text = ""
            headerIcon(R.drawable.w_sun)
            if (compact) {
                val r = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                r.addView(small(Palette.INK, 12.5f, 2).apply {
                    text = if (Weather.hasPlace(context)) "Getting forecast…" else "Tap to choose city"
                })
                body.addView(r)
            } else {
                body.addView(ImageView(context).apply {
                    setImageResource(R.drawable.w_sun)
                    imageTintList = ColorStateList.valueOf(Palette.SILVER)
                }, LayoutParams(dp(26), dp(26)))
                body.addView(small(Palette.INK, 13f).apply {
                    text = if (Weather.hasPlace(context)) "Getting the forecast…" else "Tap to choose your city"
                    setPadding(0, dp(8), 0, 0)
                })
            }
            return
        }
        headerIcon(Weather.icon(w.code, w.isDay), Palette.INK)
        titleView.text = if (!wide) w.city.ifBlank { "Weather" } else listOf("Weather", w.city).filter { it.isNotBlank() }.joinToString(" · ")
        val today = w.days.firstOrNull()
        range.text = if (wide && today != null) "H ${today.max}°  L ${today.min}°" else ""

        if (compact) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(big().apply {
                textSize = 30f
                text = "${w.temp}°"
            })
            val meta = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(10), 0, 0, 0)
            }
            meta.addView(small(Palette.INK, 12f, 1).apply { text = Weather.describe(w.code) })
            today?.let { d -> meta.addView(small(Palette.SILVER, 10.5f, 1).apply { text = "H ${d.max}°  L ${d.min}°" }) }
            row.addView(meta, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (wide) for (h in w.hours.take(3)) row.addView(hourCol(h), LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT))
            body.addView(row)
            return
        }

        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        val now = LinearLayout(context).apply { orientation = VERTICAL }
        now.addView(big().apply {
            textSize = bigSize()
            text = "${w.temp}°"
        })
        now.addView(small(Palette.INK, 12.5f, 1).apply {
            text = Weather.describe(w.code)
            setPadding(0, dp(4), 0, 0)
        })
        if (!wide && today != null) {
            now.addView(small(Palette.SILVER, 11f, 1).apply {
                text = "H ${today.max}°  L ${today.min}°"
                setPadding(0, dp(2), 0, 0)
            })
            now.addView(TempRangeBar(context, today.min, today.max, today.min, today.max, w.temp), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply { topMargin = dp(6) })
        }
        row.addView(now, LayoutParams(if (!wide) ViewGroup.LayoutParams.MATCH_PARENT else dp(112), ViewGroup.LayoutParams.WRAP_CONTENT))
        if (wide) {
            for (h in w.hours.take(if (tall || size == HomeWidgets.LARGE) 5 else 4)) row.addView(hourCol(h), LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        body.addView(row)
        if (tall || size == HomeWidgets.LARGE) {
            val weekMin = w.days.minOfOrNull { it.min } ?: 0
            val weekMax = w.days.maxOfOrNull { it.max } ?: 1
            body.addView(View(context).apply { setBackgroundColor(android.graphics.Color.argb(32, 255, 255, 255)) }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                topMargin = dp(12)
                bottomMargin = dp(6)
            })
            for (d in w.days.drop(1).take(if (height >= dp(320)) 4 else 3)) {
                val r = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(5), 0, dp(5))
                }
                r.addView(small(Palette.INK, 12.5f, 1).apply {
                    text = d.dayName
                    typeface = Fonts.semibold(context)
                }, LayoutParams(dp(46), ViewGroup.LayoutParams.WRAP_CONTENT))
                r.addView(ImageView(context).apply {
                    setImageResource(Weather.icon(d.code, true))
                    imageTintList = ColorStateList.valueOf(Palette.INK)
                }, LayoutParams(dp(17), dp(17)))
                r.addView(small(Palette.SILVER, 11.5f, 1).apply {
                    text = "${d.min}°"
                    gravity = Gravity.END
                }, LayoutParams(dp(30), ViewGroup.LayoutParams.WRAP_CONTENT))
                r.addView(TempRangeBar(context, weekMin, weekMax, d.min, d.max, null), LayoutParams(0, dp(5), 1f).apply {
                    marginStart = dp(8)
                    marginEnd = dp(8)
                })
                r.addView(small(Palette.INK, 12f, 1).apply {
                    text = "${d.max}°"
                    typeface = Fonts.semibold(context)
                }, LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT))
                body.addView(r)
            }
        }
    }

    /** Apple Weather style temperature range pill bar. */
    private class TempRangeBar(
        context: Context,
        private val weekMin: Int,
        private val weekMax: Int,
        private val dayMin: Int,
        private val dayMax: Int,
        private val nowTemp: Int?,
    ) : View(context) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val r = android.graphics.RectF()
        override fun onDraw(c: android.graphics.Canvas) {
            val h = height.toFloat()
            val w = width.toFloat()
            val rad = h / 2f
            p.shader = null
            p.color = android.graphics.Color.argb(38, 255, 255, 255)
            r.set(0f, 0f, w, h)
            c.drawRoundRect(r, rad, rad, p)
            val span = (weekMax - weekMin).coerceAtLeast(1).toFloat()
            val f0 = ((dayMin - weekMin) / span).coerceIn(0f, 1f)
            val f1 = ((dayMax - weekMin) / span).coerceIn(f0, 1f)
            val left = w * f0
            val right = (w * f1).coerceAtLeast(left + h)
            p.shader = android.graphics.LinearGradient(
                left, 0f, right, 0f,
                intArrayOf(0xFF5AC8FA.toInt(), 0xFFFFD60A.toInt(), 0xFFFF6B3D.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
            r.set(left, 0f, right, h)
            c.drawRoundRect(r, rad, rad, p)
            p.shader = null
            nowTemp?.let { t ->
                val nf = ((t - weekMin) / span).coerceIn(0f, 1f)
                val cx = (w * nf).coerceIn(rad + 1f, w - rad - 1f)
                p.color = android.graphics.Color.argb(170, 0, 0, 0)
                c.drawCircle(cx, h / 2f, h * 0.62f, p)
                p.color = android.graphics.Color.WHITE
                c.drawCircle(cx, h / 2f, h * 0.44f, p)
            }
        }
    }

    /** The colour of the sky for the weather right now. */
    private fun sky(code: Int, day: Boolean): Int = when {
        code >= 95 -> 0xFF6A4BC4.toInt()
        code in 71..77 || code in 85..86 -> 0xFFA9C4E8.toInt()
        code in 51..67 || code in 80..82 -> 0xFF2F6BD0.toInt()
        code in 45..48 -> 0xFF8C939E.toInt()
        code in 2..3 -> if (day) 0xFF7A8CA8.toInt() else 0xFF464E6E.toInt()
        else -> if (day) 0xFF3A9BFF.toInt() else 0xFF4446B8.toInt()
    }

    private fun hourCol(h: Weather.Hour): View {
        val col = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        col.addView(small(Palette.SILVER, 11f, 1).apply { text = h.label })
        col.addView(ImageView(context).apply {
            setImageResource(Weather.icon(h.code, h.isDay))
            imageTintList = ColorStateList.valueOf(Palette.INK)
        }, LayoutParams(dp(18), dp(18)).apply {
            topMargin = dp(7)
            bottomMargin = dp(7)
        })
        col.addView(small(Palette.INK, 12f, 1).apply {
            text = "${h.temp}°"
            typeface = Fonts.semibold(context)
        })
        return col
    }
}

/**
 * Battery: the level big, a battery-shaped bar filling to it, and how it's
 * doing. Charging: green, with a bolt, a green glow breathing up from the
 * bottom and time until full. Low (20% or less): red, with a red glow.
 */
@SuppressLint("ViewConstructor")
class BatteryWidget(c: Context, a: WidgetActions) : BaseWidget(c, a, "Battery") {
    override val id = "battery"
    private val pct = big()
    private val cell = Capsule(c)
    private val state = small()

    init {
        spacer()
        addView(pct)
        addView(cell, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(16)).apply { topMargin = dp(10) })
        addView(state.apply { setPadding(0, dp(8), 0, 0) })
        setOnClickListener {
            try {
                context.startActivity(android.content.Intent(android.content.Intent.ACTION_POWER_USAGE_SUMMARY).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
            }
        }
        refresh()
    }

    override fun refresh() = refresh(null)

    fun refresh(batteryIntent: android.content.Intent?) {
        val bm = context.getSystemService(BatteryManager::class.java) ?: return
        // Plugged in counts as charging, from Android's last battery report.
        // (isCharging alone missed it right after plugging in, and stays
        // false while Samsung's battery protection holds the charge.)
        val sticky = batteryIntent ?: try {
            context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) {
            null
        }
        val plugged = (sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
            ?: sticky?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: 0
        val charging = bm.isCharging || plugged || status == BatteryManager.BATTERY_STATUS_CHARGING
        val low = level <= 20 && !charging
        val left = if (charging) bm.computeChargeTimeRemaining() else -1L
        val leftMin = if (left > 0) left / 60_000L else -1L
        val compact = isCompact()
        val wide = isWide()
        if (!changed("$size|$compact|$wide|$level|$charging|$low|$leftMin")) return
        val color = when {
            charging -> Palette.GREEN
            low -> Palette.RED
            else -> Palette.INK
        }
        pct.text = "$level%"
        pct.setTextColor(if (charging || low) color else Palette.INK)
        fit(pct)
        cell.fraction = level / 100f
        cell.color = color
        cell.charging = charging
        (cell.layoutParams as? LayoutParams)?.let { lp ->
            lp.height = dp(if (compact) 11 else 16)
            lp.topMargin = dp(if (compact) 4 else 10)
            cell.layoutParams = lp
        }
        titleView.text = if (charging) "Charging" else if (low) "Battery low" else "Battery"
        headerIcon(if (charging) R.drawable.ic_bolt else R.drawable.ic_battery, if (charging || low) color else Palette.SILVER)
        glow(if (charging) Palette.GREEN else if (low) Palette.RED else 0)
        state.visibility = if (compact && !wide) GONE else VISIBLE
        state.text = when {
            level >= 100 -> "Fully charged"
            charging && left > 0 -> "Full in " + ScreenTime.format(left)
            charging -> "Charging"
            low -> "Plug in soon"
            else -> "On battery"
        }
    }
}

/**
 * A battery-shaped bar: a rounded outline with a little cap, filled to
 * [fraction] in [color]. While [charging], a soft light runs along the fill.
 */
class Capsule(context: Context) : View(context) {
    var fraction = 0f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }
    var color = Palette.INK
        set(v) {
            field = v
            invalidate()
        }
    var charging = false
        set(v) {
            field = v
            if (v && isAttachedToWindow) { if (!run.isStarted) run.start() } else run.cancel()
            invalidate()
        }
    /** Plain progress bar without the battery cap (steps, storage). */
    var cap = true
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val r = android.graphics.RectF()
    private var t = 0f
    private val run = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1500L
        repeatCount = android.animation.ValueAnimator.INFINITE
        addUpdateListener {
            t = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (charging && !run.isStarted) run.start()
    }

    override fun onDetachedFromWindow() {
        run.cancel()
        super.onDetachedFromWindow()
    }

    // The charging light only runs while you can see it.
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) run.cancel() else if (charging && !run.isStarted) run.start()
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val h = height.toFloat()
        val capW = if (cap) h * 0.22f else 0f
        val w = width - capW - (if (cap) h * 0.1f else 0f)
        val rad = h * 0.36f
        // Outline and cap.
        p.style = android.graphics.Paint.Style.FILL
        p.shader = null
        p.color = android.graphics.Color.argb(38, 255, 255, 255)
        r.set(0f, 0f, w, h)
        c.drawRoundRect(r, rad, rad, p)
        if (cap) {
            p.color = android.graphics.Color.argb(70, 255, 255, 255)
            r.set(w + h * 0.1f, h * 0.3f, w + h * 0.1f + capW, h * 0.7f)
            c.drawRoundRect(r, capW / 2f, capW / 2f, p)
        }
        // Fill.
        val inset = h * 0.16f
        val fw = (w - inset * 2) * fraction
        if (fw > 0f) {
            p.color = color
            r.set(inset, inset, inset + fw.coerceAtLeast(h * 0.3f), h - inset)
            c.drawRoundRect(r, rad - inset, rad - inset, p)
            if (charging) {
                val x = inset + fw * (t * 1.4f - 0.2f)
                p.shader = android.graphics.LinearGradient(x - fw * 0.2f, 0f, x + fw * 0.2f, 0f,
                    intArrayOf(android.graphics.Color.TRANSPARENT, android.graphics.Color.argb(150, 255, 255, 255), android.graphics.Color.TRANSPARENT), null, android.graphics.Shader.TileMode.CLAMP)
                c.drawRoundRect(r, rad - inset, rad - inset, p)
                p.shader = null
            }
        }
    }
}

@SuppressLint("ViewConstructor")
class StepsWidget(c: Context, a: WidgetActions) : BaseWidget(c, a, "Steps") {
    override val id = "steps"
    private val stepsText = big()
    private val dots = Capsule(c).apply {
        cap = false
        color = if (Palette.ACCENT == Palette.INK) 0xFFFF6B3D.toInt() else Palette.ACCENT
    }
    private val sub = small()

    init {
        spacer()
        addView(stepsText)
        addView(dots, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(12)).apply { topMargin = dp(10) })
        addView(sub.apply { setPadding(0, dp(8), 0, 0) })
        setOnClickListener {
            if (!Steps.allowed(context)) actions.askPermission(android.Manifest.permission.ACTIVITY_RECOGNITION)
        }
        refresh()
    }

    override fun refresh() {
        val goal = Prefs.get(context).getInt(Prefs.STEP_GOAL, 6000)
        val avail = Steps.available(context)
        val allowed = Steps.allowed(context)
        val s = Steps.today.coerceAtLeast(0)
        val compact = isCompact()
        val wide = isWide()
        if (!changed("$size|$compact|$wide|$goal|$avail|$allowed|$s")) return
        fit(stepsText)
        // The goal reached: a green glow for the rest of the day.
        val reached = allowed && Steps.today >= goal
        glow(if (reached) Palette.GREEN else 0, pulse = false)
        dots.color = when {
            reached -> Palette.GREEN
            Palette.ACCENT == Palette.INK -> 0xFFFF6B3D.toInt()
            else -> Palette.ACCENT
        }
        sub.visibility = if (compact && !wide) GONE else VISIBLE
        when {
            !avail -> {
                stepsText.text = "…"
                dots.fraction = 0f
                sub.text = "No step sensor"
            }
            !allowed -> {
                stepsText.text = "0"
                dots.fraction = 0f
                sub.text = "Tap to count steps"
            }
            else -> {
                stepsText.text = String.format(java.util.Locale.getDefault(), "%,d", s)
                dots.fraction = s / goal.toFloat()
                val pct = (s * 100 / goal).coerceAtMost(999)
                val km = String.format(java.util.Locale.getDefault(), "%.1f km", s * 0.00075)
                sub.text = when {
                    reached -> "Goal met · $km"
                    wide -> "$pct% of ${String.format(java.util.Locale.getDefault(), "%,d", goal)} · $km"
                    else -> "$pct% of ${String.format(java.util.Locale.getDefault(), "%,d", goal)}"
                }
            }
        }
    }
}

@SuppressLint("ViewConstructor")
class AgendaWidget(c: Context, a: WidgetActions) : BaseWidget(c, a, "Today") {
    override val id = "agenda"
    private val day = c.text(46f, Palette.INK).apply { typeface = Fonts.light(c) }
    private val month = c.text(10.5f, Palette.SILVER, caps = true)
    private val list = LinearLayout(c).apply { orientation = VERTICAL }
    private val left = LinearLayout(c).apply { orientation = VERTICAL }
    private val row = LinearLayout(c)

    init {
        removeView(header)
        header.removeView(titleView)
        left.addView(titleView)
        left.addView(day, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        left.addView(month.apply { setPadding(0, dp(4), 0, 0) })
        addView(row, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setOnClickListener {
            if (!Agenda.allowed(context)) actions.askPermission(android.Manifest.permission.READ_CALENDAR) else actions.openCalendar()
        }
        refresh()
    }

    override fun refresh() {
        val now = Date()
        val allowed = Agenda.allowed(context)
        val evs = if (allowed) Agenda.today(context) else emptyList()
        val t0 = System.currentTimeMillis()
        val compact = isCompact()
        val wide = isWide()
        val tall = isTall()
        val sig = "$size|$compact|$wide|$tall|" + DateFormat.format("yyyyMMdd", now) + "|$allowed|" + evs.joinToString { "${it.title}${it.begin}${it.end}${it.begin <= t0 && it.end > t0}" }
        if (!changed(sig)) return
        titleView.text = DateFormat.format("EEEE", now)
        day.text = DateFormat.format("d", now)
        day.textSize = when {
            compact -> 34f
            tall || size == HomeWidgets.LARGE -> 54f
            else -> 44f
        }
        month.text = DateFormat.format("MMMM", now)
        row.removeAllViews()
        list.removeAllViews()
        (left.parent as? ViewGroup)?.removeView(left)
        (list.parent as? ViewGroup)?.removeView(list)
        if (wide && !tall) {
            row.orientation = HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.addView(left, LayoutParams(dp(92), ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(list, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        } else {
            row.orientation = VERTICAL
            row.gravity = Gravity.TOP
            row.addView(left)
            row.addView(list, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(if (compact) 4 else 8) })
        }
        val max = when {
            compact -> 1
            tall || size == HomeWidgets.LARGE -> ((height - dp(126)) / dp(44)).coerceIn(2, 7)
            wide -> 3
            else -> 2
        }
        if (!allowed) {
            list.addView(small(Palette.INK, 13f, 3).apply {
                text = "Tap to show your events here"
                setPadding(0, if (size == HomeWidgets.MEDIUM) dp(18) else 0, 0, 0)
            })
            return
        }
        val events = evs.take(max)
        if (events.isEmpty()) {
            list.addView(small(Palette.SILVER, 13f, 3).apply {
                text = "Nothing else today"
                setPadding(0, if (size == HomeWidgets.MEDIUM) dp(18) else 0, 0, 0)
            })
            return
        }
        val t = System.currentTimeMillis()
        for (e in events) {
            val r = LinearLayout(context).apply {
                orientation = HORIZONTAL
                setPadding(0, dp(5), 0, dp(4))
            }
            val live = e.begin <= t && e.end > t
            r.addView(View(context).apply {
                background = context.round(if (live) Palette.RED else android.graphics.Color.argb(90, 255, 255, 255), dpf(2f))
            }, LayoutParams(dp(3), ViewGroup.LayoutParams.MATCH_PARENT))
            val texts = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(10), 0, 0, 0)
            }
            texts.addView(context.text(13.5f, Palette.INK, bold = true).apply { text = e.title })
            texts.addView(small(if (live) Palette.RED else Palette.SILVER, 11.5f, 1).apply {
                text = if (e.allDay) "All day" else if (live) "Now · until " + DateFormat.getTimeFormat(context).format(Date(e.end)) else DateFormat.getTimeFormat(context).format(Date(e.begin))
                setPadding(0, dp(2), 0, 0)
            })
            r.addView(texts, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            list.addView(r)
        }
    }
}

@SuppressLint("ViewConstructor")
class ScreenTimeWidget(c: Context, a: WidgetActions) : BaseWidget(c, a, "Screen time") {
    override val id = "screen"
    private val total = big()
    private val apps = LinearLayout(c).apply { orientation = VERTICAL }
    private val sub = small()

    init {
        spacer()
        addView(total)
        addView(apps, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        addView(sub)
        setOnClickListener {
            if (!ScreenTime.allowed(context)) actions.openUsageAccess()
        }
        refresh()
    }

    override fun refresh() {
        val r = ScreenTime.today(context)
        val sig = "$size|${ScreenTime.allowed(context)}|" + (r?.let { x -> "${x.totalMs / 60_000}|" + x.top.joinToString { "${it.first}${it.second / 60_000}" } } ?: "none")
        if (!changed(sig)) return
        apps.removeAllViews()
        fit(total)
        headerIcon(R.drawable.ic_clock)
        if (r == null) {
            total.text = "…"
            sub.text = if (ScreenTime.allowed(context)) "Adding it up…" else "Tap to allow usage access"
            return
        }
        total.text = ScreenTime.format(r.totalMs)
        sub.text = ""
        if (size == HomeWidgets.SMALL) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for ((pkg, _) in r.top) {
                val app = AppRepo.byPkg(pkg) ?: continue
                row.addView(AppIconView(context, app, 24, false, liveGlass = false).apply {
                    setOnClickListener { actions.launchPackage(pkg, it) }
                }, LayoutParams(dp(36), dp(34)))
            }
            apps.addView(row)
            return
        }
        // Medium / Large: a row per app with a bar for its share of the day.
        val rows = ((height - dp(104)) / dp(36)).coerceIn(1, if (size == HomeWidgets.LARGE) r.top.size.coerceAtLeast(1) else 3)
        val max = r.top.firstOrNull()?.second?.coerceAtLeast(1L) ?: 1L
        for ((idx, pair) in r.top.take(rows).withIndex()) {
            val (pkg, ms) = pair
            val app = AppRepo.byPkg(pkg) ?: continue
            val line = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(3), 0, dp(3))
            }
            line.addView(AppIconView(context, app, 22, false, liveGlass = false), LayoutParams(dp(34), dp(30)))
            val mid = LinearLayout(context).apply { orientation = VERTICAL }
            mid.addView(small(Palette.INK, 12.5f, 1).apply { text = app.label })
            mid.addView(BarView(context).apply {
                fraction = ms / max.toFloat()
                bar = if (idx == 0) (if (Palette.ACCENT == Palette.INK) Palette.INK else Palette.ACCENT) else Palette.SILVER
                track = android.graphics.Color.argb(38, 255, 255, 255)
            }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply { topMargin = dp(4) })
            line.addView(mid, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
            line.addView(small(Palette.SILVER, 11.5f, 1).apply {
                text = ScreenTime.format(ms)
                setPadding(dp(10), 0, 0, 0)
            })
            line.setOnClickListener { actions.launchPackage(pkg, it) }
            apps.addView(line)
        }
    }
}

@SuppressLint("ViewConstructor")
class NoteWidget(c: Context, a: WidgetActions) : BaseWidget(c, a, "Note") {
    override val id = "note"
    private val note = c.text(15f, Palette.INK, lines = 5).apply { setLineSpacing(0f, 1.18f) }

    init {
        header.addView(ImageView(c).apply {
            setImageResource(R.drawable.ic_edit)
            imageTintList = ColorStateList.valueOf(Palette.GREY)
        }, LayoutParams(dp(14), dp(14)))
        addView(note, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
        setOnClickListener { actions.editNote() }
        refresh()
    }

    override fun refresh() {
        val t = Prefs.get(context).getString(Prefs.NOTE, "").orEmpty()
        val lines = ((height - dp(54)) / dp(22)).coerceIn(2, 16)
        if (!changed("$size|$lines|$t")) return
        note.text = t.ifEmpty { "Tap to write something" }
        note.setTextColor(if (t.isEmpty()) Palette.SILVER else Palette.INK)
        note.maxLines = if (height > 0) lines else when (size) {
            HomeWidgets.LARGE -> 14
            HomeWidgets.MEDIUM -> 4
            else -> 5
        }
        note.textSize = if (isTall() || size == HomeWidgets.LARGE) 16.5f else 14.5f
    }
}

@SuppressLint("ViewConstructor")
class PhotoWidget(c: Context, a: WidgetActions) : BaseWidget(c, a, "Photo") {
    override val id = "photo"
    private val image = ImageView(c).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
    }
    private val hint = small(Palette.INK, 13f, 3)

    private val emptyIcon = ImageView(c).apply {
        setImageResource(R.drawable.ic_image)
        imageTintList = ColorStateList.valueOf(Palette.SILVER)
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = c.round(android.graphics.Color.argb(36, 255, 255, 255), dpf(14f))
    }

    init {
        // The photo fills the whole card, corner to corner.
        setPadding(0, 0, 0, 0)
        removeView(header)
        header.removeView(titleView)
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) {
                o.setRoundRect(0, 0, v.width, v.height, dpf(26f))
            }
        }
        val frame = FrameLayout(c)
        frame.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(LinearLayout(c).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            addView(titleView)
            addView(View(c), LayoutParams(1, 0, 1f))
            addView(emptyIcon, LayoutParams(dp(42), dp(42)).apply { bottomMargin = dp(8) })
            addView(hint)
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(frame, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setOnClickListener { actions.pickPhoto() }
        refresh()
    }

    private var shownStamp = -1L

    /** Decodes the photo only when it changed, off the main thread, sized for the widget. */
    override fun refresh() {
        val stamp = Prefs.get(context).getLong(KEY, 0L)
        val f = Prefs.picFile(context, KEY)
        if (stamp == 0L || !f.exists()) {
            shownStamp = 0L
            show(null)
            return
        }
        if (stamp == shownStamp) return
        shownStamp = stamp
        cache?.takeIf { cacheStamp == stamp }?.let { show(it); return }
        val target = (resources.displayMetrics.widthPixels * 0.9f).toInt()
        DataIo.exec.execute {
            val bmp = try {
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(f.absolutePath, o)
                var sample = 1
                while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= target) sample *= 2
                android.graphics.BitmapFactory.decodeFile(f.absolutePath, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            } catch (_: Throwable) {
                null
            }
            DataIo.main.post {
                cache = bmp
                cacheStamp = stamp
                if (isAttachedToWindow) show(bmp)
            }
        }
    }

    private fun show(bmp: android.graphics.Bitmap?) {
        image.setImageBitmap(bmp)
        val empty = bmp == null
        titleView.visibility = if (empty) VISIBLE else GONE
        emptyIcon.visibility = if (empty && !isCompact()) VISIBLE else GONE
        hint.visibility = if (empty) VISIBLE else GONE
        hint.text = "Tap to pick a photo"
    }

    companion object {
        const val KEY = "w_photo"
        /** Kept across rebuilds of the home screen. */
        private var cache: android.graphics.Bitmap? = null
        private var cacheStamp = 0L
    }
}

/**
 * Countdown in one tap. The phone's clock app runs the real timer (so it
 * rings even if the launcher is closed); this shows it counting down.
 */
@SuppressLint("ViewConstructor")
class TimerWidget(c: Context, a: WidgetActions) : BaseWidget(c, a, "Timer") {
    override val id = "timer"
    private val time = big()
    private val sub = small()
    private val progress = Capsule(c).apply {
        cap = false
        visibility = GONE
        color = if (Palette.ACCENT == Palette.INK) 0xFFFF9F0A.toInt() else Palette.ACCENT
    }
    private val chips = LinearLayout(c).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            if (running()) postDelayed(this, 1000L)
        }
    }

    init {
        spacer()
        addView(time)
        addView(progress, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply { topMargin = dp(8) })
        addView(sub.apply { setPadding(0, dp(6), 0, 0) })
        addView(chips, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        setOnClickListener {
            if (running()) {
                Prefs.get(context).edit().remove(END).remove(DUR).apply()
                refresh()
            } else {
                start(Prefs.get(context).getInt(LAST, 5))
            }
        }
        refresh()
    }

    private fun running() = Prefs.get(context).getLong(END, 0L) > System.currentTimeMillis()

    private fun start(min: Int) {
        val durMs = min * 60_000L
        val end = System.currentTimeMillis() + durMs
        Prefs.get(context).edit().putLong(END, end).putLong(DUR, durMs).putInt(LAST, min).apply()
        try {
            context.startActivity(
                android.content.Intent(android.provider.AlarmClock.ACTION_SET_TIMER)
                    .putExtra(android.provider.AlarmClock.EXTRA_LENGTH, min * 60)
                    .putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, "Halo Launcher")
                    .putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (_: Exception) {
            android.widget.Toast.makeText(context, "No clock app to run the timer", android.widget.Toast.LENGTH_SHORT).show()
        }
        bounce()
        refresh()
        removeCallbacks(ticker)
        postDelayed(ticker, 1000L)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(ticker)
        if (running()) postDelayed(ticker, 1000L)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        removeCallbacks(ticker)
        if (visibility == VISIBLE && running()) post(ticker)
    }

    override fun refresh() {
        fit(time)
        val p = Prefs.get(context)
        val end = p.getLong(END, 0L)
        val left = end - System.currentTimeMillis()
        if (left > 0) {
            if (changed("run")) chips.removeAllViews()
            val durMs = p.getLong(DUR, (p.getInt(LAST, 5) * 60_000L)).coerceAtLeast(1000L)
            progress.visibility = VISIBLE
            progress.fraction = (left.toFloat() / durMs).coerceIn(0f, 1f)
            val s = (left + 999) / 1000
            time.text = if (s >= 3600) String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) else String.format(java.util.Locale.US, "%02d:%02d", s / 60, s % 60)
            sub.text = "Ends " + DateFormat.getTimeFormat(context).format(Date(end)) + " · tap to hide"
            return
        }
        progress.visibility = GONE
        val last = p.getInt(LAST, 5)
        if (!changed("idle|$size|${isWide()}|$last") && chips.childCount > 0) return
        chips.removeAllViews()
        time.text = String.format(java.util.Locale.US, "%02d:00", last)
        sub.text = "Tap to start"
        val choices = if (isWide() || size != HomeWidgets.SMALL) listOf(1, 3, 5, 10, 25, 60) else listOf(5, 10, 25)
        for (m in choices) {
            chips.addView(context.text(12f, if (m == last) android.graphics.Color.BLACK else Palette.INK, bold = true).apply {
                text = if (m >= 60) "${m / 60}h" else "${m}m"
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(6))
                background = context.round(if (m == last) Palette.INK else android.graphics.Color.argb(46, 255, 255, 255), dpf(14f))
                setOnClickListener { start(m) }
            }, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (chips.childCount > 0) marginStart = dp(6) })
        }
    }

    companion object {
        const val END = "timer_end"
        const val DUR = "timer_dur"
        const val LAST = "timer_last"
    }
}

/** Keeps a view square ("Small" widgets). */
class SquareFrame(context: Context) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.EXACTLY))
    }
}


/** An analog clock: recessed dial ring, date window, tapered hands, accent center pin. */
@SuppressLint("ViewConstructor")
class AnalogWidget(c: Context, a: WidgetActions) : BaseWidget(c, a, "Clock") {
    override val id = "analog"
    private val face = object : View(c) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = android.graphics.Paint.Cap.ROUND
            textAlign = android.graphics.Paint.Align.CENTER
        }
        private val rect = android.graphics.RectF()
        override fun onDraw(cv: android.graphics.Canvas) {
            val r = minOf(width, height) / 2f * 0.92f
            if (r <= 4f) return
            val cx = width / 2f
            val cy = height / 2f
            // Subtle recessed dial ring.
            p.style = android.graphics.Paint.Style.FILL
            p.color = android.graphics.Color.argb(18, 255, 255, 255)
            cv.drawCircle(cx, cy, r, p)
            p.style = android.graphics.Paint.Style.STROKE
            p.strokeWidth = r * 0.018f
            p.color = android.graphics.Color.argb(42, 255, 255, 255)
            cv.drawCircle(cx, cy, r, p)

            for (i in 0 until 60) {
                val major = i % 5 == 0
                val quarter = i % 15 == 0
                p.color = if (quarter) Palette.INK else if (major) android.graphics.Color.argb(190, 255, 255, 255) else android.graphics.Color.argb(58, 255, 255, 255)
                p.strokeWidth = if (quarter) r * 0.044f else if (major) r * 0.03f else r * 0.014f
                val a = Math.toRadians(i * 6.0)
                val o = r * 0.94f
                val inner = r * if (quarter) 0.78f else if (major) 0.82f else 0.88f
                cv.drawLine(cx + (Math.sin(a) * inner).toFloat(), cy - (Math.cos(a) * inner).toFloat(), cx + (Math.sin(a) * o).toFloat(), cy - (Math.cos(a) * o).toFloat(), p)
            }
            val t = java.util.Calendar.getInstance()
            // Subtle date pill window at 6 o'clock when large enough.
            if (r >= dpf(48f)) {
                val lbl = DateFormat.format("EEE d", t).toString().uppercase()
                p.style = android.graphics.Paint.Style.FILL
                p.typeface = Fonts.semibold(c)
                p.textSize = r * 0.16f
                val tw = p.measureText(lbl)
                val pw = tw + r * 0.22f
                val ph = r * 0.28f
                val py = cy + r * 0.36f
                rect.set(cx - pw / 2f, py - ph / 2f, cx + pw / 2f, py + ph / 2f)
                p.color = android.graphics.Color.argb(38, 255, 255, 255)
                cv.drawRoundRect(rect, ph / 2f, ph / 2f, p)
                p.color = Palette.SILVER
                val fm = p.fontMetrics
                cv.drawText(lbl, cx, py - (fm.ascent + fm.descent) / 2f, p)
            }

            val m = t.get(java.util.Calendar.MINUTE) + t.get(java.util.Calendar.SECOND) / 60f
            val h = t.get(java.util.Calendar.HOUR) + m / 60f
            val accent = if (Palette.ACCENT == Palette.INK) Palette.RED else Palette.ACCENT
            fun hand(deg: Float, len: Float, tail: Float, w: Float, col: Int) {
                val a = Math.toRadians(deg.toDouble())
                val sx = Math.sin(a).toFloat()
                val cyf = Math.cos(a).toFloat()
                p.style = android.graphics.Paint.Style.STROKE
                p.strokeWidth = w
                p.color = android.graphics.Color.argb(70, 0, 0, 0)
                cv.drawLine(cx - sx * tail, cy + cyf * tail + r * 0.02f, cx + sx * len, cy - cyf * len + r * 0.02f, p)
                p.color = col
                cv.drawLine(cx - sx * tail, cy + cyf * tail, cx + sx * len, cy - cyf * len, p)
            }
            hand(h * 30f, r * 0.48f, r * 0.08f, r * 0.075f, Palette.INK)
            hand(m * 6f, r * 0.72f, r * 0.1f, r * 0.048f, Palette.INK)
            p.style = android.graphics.Paint.Style.FILL
            p.color = accent
            cv.drawCircle(cx, cy, r * 0.068f, p)
            p.color = android.graphics.Color.BLACK
            cv.drawCircle(cx, cy, r * 0.028f, p)
        }
    }

    init {
        removeView(header)
        setPadding(dp(10), dp(10), dp(10), dp(10))
        addView(face, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setOnClickListener {
            try {
                context.startActivity(android.content.Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
            }
        }
    }

    override fun refresh() {
        val t = java.util.Calendar.getInstance()
        val key = "${t.get(java.util.Calendar.HOUR_OF_DAY)}:${t.get(java.util.Calendar.MINUTE)}"
        if (changed(key)) face.invalidate()
    }
}

/** This month: a small calendar with today centered accurately in your colour. */
@SuppressLint("ViewConstructor")
class MonthWidget(c: Context, a: WidgetActions) : BaseWidget(c, a, "Month") {
    override val id = "month"
    private val dayPill = c.text(10.5f, Palette.INK, bold = true).apply {
        setPadding(dp(7), dp(2), dp(7), dp(2))
        background = c.round(android.graphics.Color.argb(38, 255, 255, 255), dpf(9f))
    }
    private val grid = object : View(c) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = Fonts.semibold(c)
        }
        override fun onDraw(cv: android.graphics.Canvas) {
            val cal = java.util.Calendar.getInstance()
            val today = cal.get(java.util.Calendar.DAY_OF_MONTH)
            val days = cal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
            cal.set(java.util.Calendar.DAY_OF_MONTH, 1)
            val first = cal.firstDayOfWeek
            val offset = Math.floorMod(cal.get(java.util.Calendar.DAY_OF_WEEK) - first, 7)
            val rows = (offset + days + 6) / 7 + 1
            val cw = width / 7f
            val ch = height / rows.toFloat()
            p.textSize = minOf(cw, ch) * 0.50f
            val fm = p.fontMetrics
            val textOffset = -(fm.ascent + fm.descent) / 2f
            val names = java.text.DateFormatSymbols.getInstance().shortWeekdays
            for (i in 0 until 7) {
                val wd = ((first - 1 + i) % 7) + 1
                val weekend = wd == java.util.Calendar.SATURDAY || wd == java.util.Calendar.SUNDAY
                p.color = if (weekend) Palette.DIM else Palette.GREY
                cv.drawText(names[wd].take(1).uppercase(), cw * (i + 0.5f), ch * 0.5f + textOffset, p)
            }
            for (d in 1..days) {
                val pos = offset + d - 1
                val col = pos % 7
                val wd = ((first - 1 + col) % 7) + 1
                val weekend = wd == java.util.Calendar.SATURDAY || wd == java.util.Calendar.SUNDAY
                val x = cw * (col + 0.5f)
                val cy = ch * (pos / 7 + 1.5f)
                if (d == today) {
                    p.color = if (Palette.ACCENT == Palette.INK) Palette.RED else Palette.ACCENT
                    cv.drawCircle(x, cy, minOf(cw, ch) * 0.44f, p)
                    p.color = android.graphics.Color.WHITE
                } else {
                    p.color = if (weekend) Palette.GREY else Palette.INK
                }
                cv.drawText(d.toString(), x, cy + textOffset, p)
            }
        }
    }

    init {
        headerIcon(R.drawable.ic_calendar)
        header.addView(dayPill)
        addView(grid, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(6) })
        setOnClickListener { actions.openCalendar() }
        refresh()
    }

    override fun refresh() {
        val now = Date()
        val key = DateFormat.format("yyyyMMdd", now).toString()
        if (!changed(key)) return
        titleView.text = DateFormat.format("MMMM", now)
        dayPill.text = DateFormat.format("d", now)
        grid.invalidate()
    }
}

/** Days until a date you pick ("Exams", "Birthday"…). */
@SuppressLint("ViewConstructor")
class CountdownWidget(c: Context, a: WidgetActions) : BaseWidget(c, a, "Countdown") {
    override val id = "countdown"
    private val days = big()
    private val sub = small()

    init {
        spacer()
        addView(days)
        addView(sub.apply { setPadding(0, dp(6), 0, 0) })
        setOnClickListener { pick() }
        refresh()
    }

    private fun pick() {
        val cal = java.util.Calendar.getInstance()
        val at = Prefs.get(context).getLong("cd_date", 0L)
        if (at > 0) cal.timeInMillis = at
        android.app.DatePickerDialog(context, android.R.style.Theme_DeviceDefault_Dialog_Alert, { _, y, m, d ->
            val t = java.util.Calendar.getInstance().apply {
                set(y, m, d, 0, 0, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            val input = android.widget.EditText(android.view.ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault)).apply {
                hint = "What is it? (e.g. Exams)"
                setText(Prefs.get(context).getString("cd_title", ""))
            }
            android.app.AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Counting down to")
                .setView(FrameLayout(context).apply {
                    setPadding(dp(20), dp(8), dp(20), 0)
                    addView(input)
                })
                .setPositiveButton("Save") { _, _ ->
                    Prefs.get(context).edit().putLong("cd_date", t.timeInMillis).putString("cd_title", input.text.toString().trim()).apply()
                    refresh()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }, cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH), cal.get(java.util.Calendar.DAY_OF_MONTH)).show()
    }

    override fun refresh() {
        val p = Prefs.get(context)
        val at = p.getLong("cd_date", 0L)
        val title = p.getString("cd_title", "").orEmpty()
        val today = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        if (!changed("$size|$at|$title|$today")) return
        fit(days)
        if (at == 0L) {
            titleView.text = "Countdown"
            days.text = "…"
            sub.text = "Tap to pick a date"
            return
        }
        val n = Math.round((at - today) / 86_400_000.0).toInt()
        titleView.text = title.ifEmpty { "Countdown" }
        days.text = kotlin.math.abs(n).toString()
        glow(if (n == 0) Palette.GREEN else 0, pulse = n == 0)
        days.setTextColor(if (n == 0) Palette.GREEN else Palette.INK)
        sub.text = when {
            n == 0 -> "It's today"
            n == 1 -> "day to go · " + DateFormat.format("d MMM", Date(at))
            n > 0 -> "days to go · " + DateFormat.format("d MMM", Date(at))
            else -> "days ago · " + DateFormat.format("d MMM", Date(at))
        }
    }
}

/** Storage: used and free, in dots. */
@SuppressLint("ViewConstructor")
class StorageWidget(c: Context, a: WidgetActions) : BaseWidget(c, a, "Storage") {
    override val id = "storage"
    private val pct = big()
    private val dots = Capsule(c).apply { cap = false }
    private val sub = small()

    init {
        spacer()
        addView(pct)
        addView(dots, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(12)).apply { topMargin = dp(10) })
        addView(sub.apply { setPadding(0, dp(8), 0, 0) })
        setOnClickListener {
            try {
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
            }
        }
        refresh()
    }

    override fun refresh() {
        val st = android.os.StatFs(android.os.Environment.getDataDirectory().path)
        val total = st.totalBytes.toDouble()
        if (total <= 0.0) return
        val free = st.availableBytes.toDouble()
        val used = ((total - free) / total).coerceIn(0.0, 1.0)
        val usedPct = (used * 100).toInt()
        val freeGb = (free / 1e9).toInt()
        val totalGb = (total / 1e9).toInt()
        val wide = isWide()
        if (!changed("$size|$wide|$usedPct|$freeGb|$totalGb")) return
        pct.text = "$usedPct%"
        fit(pct)
        dots.fraction = used.toFloat()
        dots.color = when {
            used > 0.9 -> Palette.RED
            used > 0.75 -> 0xFFFF9F0A.toInt()
            else -> Palette.INK
        }
        // Nearly full: a red glow.
        glow(if (used > 0.9) Palette.RED else 0, pulse = false)
        sub.text = if (wide) {
            String.format(java.util.Locale.getDefault(), "%.0f GB used · %.0f GB free of %.0f GB", (total - free) / 1e9, free / 1e9, total / 1e9)
        } else {
            String.format(java.util.Locale.getDefault(), "%.0f GB free of %.0f GB", free / 1e9, total / 1e9)
        }
    }
}


/** The music player as a widget: it brings its own card (cover glow, controls). */
@SuppressLint("ViewConstructor")
class MusicWidget(c: Context, a: WidgetActions) : BaseWidget(c, a, "Music") {
    override val id = "music"
    private val card = MusicCard(c) { cmd -> actions.musicCommand(cmd) }

    init {
        removeView(header)
        setPadding(0, 0, 0, 0)
        background = null
        setOnTouchListener(null)
        addView(card, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    override fun refresh() {
        // Only what changed: the cover, blur and colours are redone when the song does.
        card.bind(HaloLink.music)
    }

    fun tick() = card.tick()
}
