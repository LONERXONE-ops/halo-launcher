package com.lonerxone.halo.launcher

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.PorterDuff
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.util.LruCache
import java.text.Collator
import java.util.concurrent.Executors

/** One launchable activity (an app as it appears in the drawer). */
class App(
    val label: String,
    val component: ComponentName,
    val user: UserHandle,
    val category: Int,
    val info: LauncherActivityInfo,
) {
    val pkg: String get() = component.packageName
    /** Stable id for prefs: "pkg/class" (+ "#user" for work profiles). */
    val key: String = component.flattenToShortString() + if (user == Process.myUserHandle()) "" else "#" + user.hashCode()
}

/**
 * All launchable apps for every profile, read through LauncherApps (the same
 * API Launcher3, Olauncher and KISS use), kept fresh with its package callback.
 */
object AppRepo {
    var apps: List<App> = emptyList()
        private set
    @Volatile
    private var byKeyMap: Map<String, App> = emptyMap()
    @Volatile
    private var byPkgMap: Map<String, App> = emptyMap()
    /** Increments whenever the app list changes, for cheap dirty checks. */
    @Volatile
    var version = 0
        private set
    private val listeners = mutableListOf<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var registered = false

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    fun byKey(key: String): App? = byKeyMap[key]

    fun byPkg(pkg: String): App? = byPkgMap[pkg]

    fun hasPkg(pkg: String): Boolean = pkg in byPkgMap

    private fun setApps(list: List<App>) {
        apps = list
        val km = HashMap<String, App>(list.size)
        val pm = HashMap<String, App>(list.size)
        for (a in list) {
            km[a.key] = a
            pm.putIfAbsent(a.pkg, a)
        }
        byKeyMap = km
        byPkgMap = pm
        version++
    }

    fun load(ctx: Context) {
        val app = ctx.applicationContext
        if (!registered) {
            registered = true
            val la = app.getSystemService(LauncherApps::class.java)
            la.registerCallback(object : LauncherApps.Callback() {
                override fun onPackageRemoved(packageName: String, user: UserHandle) = reload(app, packageName)
                override fun onPackageAdded(packageName: String, user: UserHandle) = reload(app, packageName)
                override fun onPackageChanged(packageName: String, user: UserHandle) = reload(app, packageName)
                override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload(app, null)
                override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload(app, null)
            }, main)
        }
        if (apps.isEmpty()) {
            // First start (or the launcher was closed by Android to save
            // memory): read the app list right away so the dock and home
            // icons appear in the very first frame instead of popping in.
            setApps(
                try {
                    query(app)
                } catch (_: Exception) {
                    emptyList()
                },
            )
            for (l in listeners.toList()) l()
        } else {
            reload(app, null)
        }
    }

    private fun reload(ctx: Context, changedPkg: String?) {
        IconPacks.forgetInstalled()
        if (changedPkg != null) Icons.forget(changedPkg)
        io.execute {
            val list = query(ctx)
            main.post {
                setApps(list)
                for (l in listeners.toList()) l()
            }
        }
    }

    private fun query(ctx: Context): List<App> {
        val la = ctx.getSystemService(LauncherApps::class.java)
        val um = ctx.getSystemService(UserManager::class.java)
        val collator = Collator.getInstance()
        val out = ArrayList<App>()
        for (user in um.userProfiles) {
            val acts = try {
                la.getActivityList(null, user)
            } catch (_: Exception) {
                continue
            }
            for (a in acts) {
                try {
                    // Our own entries stay out, except Launcher settings, which is meant to be there.
                    if (a.componentName.packageName == ctx.packageName && !a.componentName.className.endsWith("SettingsShortcut")) continue
                    out += App(a.label.toString().trim(), a.componentName, user, a.applicationInfo.category, a)
                } catch (_: Exception) {
                }
            }
        }
        out.sortWith { x, y -> collator.compare(x.label, y.label) }
        return out
    }

    /** Opens an app with the scale-up animation from where it was tapped. */
    fun launch(ctx: Context, app: App, from: android.view.View?) {
        val la = ctx.getSystemService(LauncherApps::class.java)
        val bounds = from?.let {
            val loc = IntArray(2)
            it.getLocationOnScreen(loc)
            android.graphics.Rect(loc[0], loc[1], loc[0] + it.width, loc[1] + it.height)
        }
        val opts = Motion.launchOptions(ctx, from)
        try {
            la.startMainActivity(app.component, app.user, bounds, opts)
            countLaunch(ctx, app)
        } catch (_: Exception) {
            android.widget.Toast.makeText(ctx, "Couldn't open ${app.label}", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun countLaunch(ctx: Context, app: App) {
        val p = Prefs.get(ctx)
        val k = Prefs.LAUNCHES + ":" + app.key
        p.edit().putInt(k, p.getInt(k, 0) + 1).apply()
    }

    fun launches(ctx: Context, app: App) = Prefs.get(ctx).getInt(Prefs.LAUNCHES + ":" + app.key, 0)

    /** The kind of app, for the sorted app list (Social, Games, Music & video…). */
    fun group(app: App): String {
        val p = app.pkg.lowercase()
        fun has(vararg w: String) = w.any { p.contains(it) }
        return when {
            app.category == ApplicationInfo.CATEGORY_GAME || has("game", "pubg", "freefire", "dts.freefireth", "codm", "efootball", "supercell", "roblox", "minecraft") -> "Games"
            has("bank", "pay", "wallet", "opay", "palmpay", "kuda", "moniepoint", "gtworld", "zenith", "access", "uba", "firstbank", "binance", "bybit", "crypto", "finance") -> "Money"
            app.category == ApplicationInfo.CATEGORY_SOCIAL || has("whatsapp", "instagram", "facebook", "twitter", "telegram", "snapchat", "tiktok", "musically", "discord", "reddit", "pinterest", "threads", "messenger", "x.android", "linkedin") -> "Social"
            app.category == ApplicationInfo.CATEGORY_AUDIO || app.category == ApplicationInfo.CATEGORY_VIDEO || has("spotify", "youtube", "netflix", "music", "boomplay", "audiomack", "crunchyroll", "player", "video", "showmax", "anime") -> "Music & video"
            app.category == ApplicationInfo.CATEGORY_IMAGE || has("camera", "gallery", "photo", "lightroom", "snapseed", "picsart", "canva", "capcut", "editor") -> "Photos"
            has("jumia", "konga", "amazon", "temu", "shein", "aliexpress", "shop", "store") && !has("vending") -> "Shopping"
            has("duolingo", "classroom", "school", "study", "learn", "edu", "quizlet", "notion", "docs", "sheets", "slides", "office", "word", "excel") -> "Study & work"
            has("chrome", "browser", "opera", "firefox", "brave", "edge") -> "Web"
            app.category == ApplicationInfo.CATEGORY_NEWS || has("news") -> "News"
            app.category == ApplicationInfo.CATEGORY_MAPS || has("maps", "uber", "bolt", "indrive", "waze") -> "Travel"
            has("com.android.", "com.samsung.", "com.sec.", "com.google.android.apps.", "settings", "clock", "calculator", "calendar", "contacts", "dialer", "messaging", "files") -> "Phone"
            else -> "Other"
        }
    }
}

/**
 * App icons. The source is the app's own icon, or your icon pack's (see
 * IconPacks). Three looks on top of that:
 * - Normal: the icon as it is.
 * - Liquid Glass: the app's symbol floating on a live pane of glass that
 *   bends your background (the tile is drawn by AppIconView).
 * - White line: every symbol in plain white.
 */
object Icons {
    const val MONO = 1
    const val ORIGINAL = 2
    /** Liquid Glass: the app's symbol floating on a pane of glass that bends your background (drawn live). */
    const val GLASS = 5
    val NAMES = mapOf(ORIGINAL to "Normal", GLASS to "Liquid Glass", MONO to "White line")

    /** [glass] = draw a glass tile behind the (transparent) symbol. */
    class Result(val bitmap: Bitmap, val glass: Boolean = false)

    private val maxCache = minOf(24 * 1024 * 1024, (Runtime.getRuntime().maxMemory() / 12).toInt().coerceAtLeast(12 * 1024 * 1024))
    private val cache = object : LruCache<String, Result>(maxCache) {
        override fun sizeOf(key: String, value: Result) = value.bitmap.byteCount
    }
    private val io = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val diskCount = java.util.concurrent.atomic.AtomicInteger(-1)

    /**
     * The icon look. Not chosen yet = follow the theme (Liquid Glass theme →
     * glass icons), because a theme should reach everything.
     */
    fun style(ctx: Context): Int {
        val p = Prefs.get(ctx)
        if (!p.contains(Prefs.ICON_STYLE)) return if (Glass.enabled(ctx)) GLASS else ORIGINAL
        return when (val v = p.getInt(Prefs.ICON_STYLE, ORIGINAL)) {
            MONO, GLASS, ORIGINAL -> v
            else -> ORIGINAL
        }
    }

    fun forget(pkg: String) {
        val prefix = "$pkg/"
        for (k in cache.snapshot().keys) if (k.startsWith(prefix)) cache.remove(k)
    }

    fun forgetAll() {
        cache.evictAll()
        IconPacks.forget()
    }

    fun cached(ctx: Context, app: App, style: Int, size: Int): Result? =
        cache.get(keyOf(app, style, size, IconPacks.current(ctx)))

    /**
     * Rendered icons are also kept on disk, so after Android closes the
     * launcher (it does that to save memory while you're in a big app) the
     * icons come straight back instead of being worked out again.
     */
    private fun diskFile(ctx: Context, app: App, style: Int, size: Int, pack: String): java.io.File {
        val stamp = try {
            java.io.File(app.info.applicationInfo.sourceDir).lastModified()
        } catch (_: Exception) {
            0L
        }
        val dir = java.io.File(ctx.cacheDir, "icons")
        return java.io.File(dir, Integer.toHexString((keyOf(app, style, size, pack) + "|" + stamp).hashCode()) + ".png")
    }

    /** Shrinks the in-memory icons to a third (memory is short); they reload from disk as needed. */
    fun trim() = cache.trimToSize(cache.maxSize() / 3)

    private fun readDisk(ctx: Context, app: App, style: Int, size: Int, pack: String): Result? {
        val f = diskFile(ctx, app, style, size, pack)
        if (!f.exists()) return null
        val g = java.io.File(f.path + ".g")
        val b = try {
            android.graphics.BitmapFactory.decodeFile(f.path)
        } catch (_: Throwable) {
            null
        } ?: return null
        return Result(b, glass = g.exists())
    }

    private fun saveDisk(ctx: Context, app: App, style: Int, size: Int, pack: String, r: Result) {
        try {
            val f = diskFile(ctx, app, style, size, pack)
            val dir = f.parentFile ?: return
            dir.mkdirs()
            // Track file count instead of listing the directory on every save.
            var count = diskCount.get()
            if (count < 0) {
                count = dir.list()?.size ?: 0
                diskCount.set(count)
            }
            if (count > 600) {
                dir.listFiles()?.forEach { it.delete() }
                diskCount.set(0)
            }
            val existed = f.exists()
            f.outputStream().use { r.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val g = java.io.File(f.path + ".g")
            if (r.glass) g.createNewFile() else g.delete()
            if (!existed) diskCount.incrementAndGet()
        } catch (_: Throwable) {
        }
    }

    private fun keyOf(app: App, style: Int, size: Int, pack: String) = "${app.key}|$style|$size|$pack|v7"

    /**
     * Checks memory cache synchronously; on miss, reads disk cache or renders
     * off the main thread. Callback passes whether it came from disk cache.
     */
    fun load(ctx: Context, app: App, style: Int, size: Int, done: (Result, Boolean) -> Unit) {
        val pack = IconPacks.current(ctx)
        val k = keyOf(app, style, size, pack)
        cache.get(k)?.let { done(it, true); return }
        val c = ctx.applicationContext
        io.execute {
            readDisk(c, app, style, size, pack)?.let { d ->
                cache.put(k, d)
                main.post { done(d, true) }
                return@execute
            }
            val r = try {
                render(c, app, style, size)
            } catch (_: Throwable) {
                null
            }
            if (r != null) {
                cache.put(k, r)
                saveDisk(c, app, style, size, pack, r)
                main.post { done(r, false) }
            }
        }
    }

    /** Right now, on this thread (for Halo, through IconProvider). */
    fun renderNow(ctx: Context, app: App, style: Int, size: Int): Result? {
        val pack = IconPacks.current(ctx)
        val k = keyOf(app, style, size, pack)
        cache.get(k)?.let { return it }
        readDisk(ctx, app, style, size, pack)?.let {
            cache.put(k, it)
            return it
        }
        val r = try {
            render(ctx, app, style, size)
        } catch (_: Throwable) {
            null
        } ?: return null
        cache.put(k, r)
        saveDisk(ctx, app, style, size, pack, r)
        return r
    }

    private fun render(ctx: Context, app: App, style: Int, size: Int): Result? {
        val density = ctx.resources.displayMetrics.densityDpi
        val own = app.info.getIcon(density) ?: return null
        // The icon pack's version of this app, if a pack is chosen and has one.
        val packed = try {
            IconPacks.iconFor(ctx, app, own, size)
        } catch (_: Throwable) {
            null
        }
        val icon = packed ?: own
        when (style) {
            MONO -> {
                if (packed == null) {
                    val glyph = monoGlyph(ctx, app, own)
                    if (glyph != null) {
                        glyph.mutate().setTint(Palette.INK)
                        glyph.setTintMode(PorterDuff.Mode.SRC_IN)
                        return Result(centred(draw(glyph, size, 1.48f), size, 0.68f))
                    }
                }
                // Any icon as a white symbol.
                val sym = symbol(icon, null, size, keepColour = false)
                return Result(sym)
            }
            GLASS -> {
                val glyph = if (packed == null) monoGlyph(ctx, app, own) else null
                return Result(glassy(symbol(icon, glyph, size, keepColour = true)), glass = true)
            }
            else -> {
                val badged = if (packed == null) ctx.packageManager.getUserBadgedIcon(icon, app.user) else icon
                return Result(roundIfSquare(draw(badged, size, 1f)))
            }
        }
    }

    /**
     * Old-style icons that are a full square picture (no shape of their own)
     * get the same rounded shape as everyone else, instead of sitting there square.
     */
    private fun roundIfSquare(b: Bitmap): Bitmap {
        val n = b.width
        if (n < 8) return b
        val k = (n * 0.04f).toInt().coerceAtLeast(1)
        val corners = listOf(b.getPixel(k, k), b.getPixel(n - 1 - k, k), b.getPixel(k, n - 1 - k), b.getPixel(n - 1 - k, n - 1 - k))
        if (corners.any { android.graphics.Color.alpha(it) < 200 }) return b
        val out = Bitmap.createBitmap(n, b.height, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        // Slightly inset so it matches the optical size of shaped and Liquid Glass icons.
        val inset = n * 0.03f
        val r = android.graphics.RectF(inset, inset, n - inset, b.height - inset)
        val rad = r.width() * 0.2237f
        c.drawRoundRect(r, rad, rad, p)
        p.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
        c.drawBitmap(b, null, r, p)
        return out
    }

    private fun monoGlyph(ctx: Context, app: App, icon: Drawable): Drawable? = try {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            (icon as? AdaptiveIconDrawable)?.monochrome ?: monochromeFromXml(ctx, app)
        } else {
            monochromeFromXml(ctx, app)
        }
    } catch (_: Throwable) {
        null
    }

    /**
     * The app's symbol on its own (transparent around it), centred and
     * sized the same for every app, for Liquid Glass and White line.
     *
     * Phones often hand out a finished picture (Samsung does), so the
     * background colour is found on a ring just inside the edge and keyed
     * out:
     * - colourful symbol on white (YouTube, Photos) keeps its colours;
     * - white symbol on colour (WhatsApp, Phone) takes the brand colour;
     * - black symbol on white (X, TikTok) turns white so it shows;
     * - icons that are already just a symbol (line icon packs) are used as they are;
     * - busy icons (gradients, photos) use the app's themed symbol, or the
     *   whole icon, smaller.
     */
    private fun symbol(icon: Drawable, glyph: Drawable?, size: Int, keepColour: Boolean): Bitmap {
        val src = draw(icon, size, 1f)
        val px = IntArray(size * size)
        src.getPixels(px, 0, size, 0, 0, size, size)

        val ring = ArrayList<Int>()
        val inset = (size * 0.075f).toInt()
        val steps = 64
        var clear = 0
        for (k in 0 until steps) {
            val a = 2.0 * Math.PI * k / steps
            val rx = (size / 2f + (size / 2f - inset) * Math.cos(a)).toInt().coerceIn(0, size - 1)
            val ry = (size / 2f + (size / 2f - inset) * Math.sin(a)).toInt().coerceIn(0, size - 1)
            val p = px[ry * size + rx]
            if (android.graphics.Color.alpha(p) > 200) ring += p
            if (android.graphics.Color.alpha(p) < 40) clear++
        }
        val bg = median(ring)
        val clean = if (ring.isEmpty()) 0.0 else ring.count { dist(it, bg) < 40.0 }.toDouble() / steps

        val sym = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        var fill = 0.6f
        when {
            // Already a symbol on nothing (line icon packs): use it as it is.
            clear > steps * 0.7 -> {
                sym.setPixels(px, 0, size, 0, 0, size, size)
                fill = 0.66f
            }
            clean > 0.6 -> {
                val bgSat = sat(bg)
                val brand = brightOnBlack(bg)
                val out = IntArray(size * size)
                val lim = size * 0.47f
                for (n in px.indices) {
                    val p = px[n]
                    val a = android.graphics.Color.alpha(p)
                    if (a == 0) continue
                    val x = n % size - size / 2f
                    val y = n / size - size / 2f
                    if (x * x + y * y > lim * lim * 1.9f) continue
                    val d = dist(p, bg)
                    var t = ((d - 30.0) / 70.0).coerceIn(0.0, 1.0)
                    t = t * t * (3 - 2 * t) * a / 255.0
                    if (t <= 0.02) continue
                    var col = p
                    when {
                        bgSat > 0.25f && luma(p) > 205 && sat(p) < 0.18f -> col = brand
                        luma(p) < 70 && sat(p) < 0.3f -> col = 0xFFF2F2F2.toInt()
                    }
                    out[n] = android.graphics.Color.argb((t * 255).toInt(), android.graphics.Color.red(col), android.graphics.Color.green(col), android.graphics.Color.blue(col))
                }
                sym.setPixels(out, 0, size, 0, 0, size, size)
            }
            glyph != null -> {
                val g = glyph.mutate()
                g.setTint(if (keepColour) brightOnBlack(average(icon)) else Palette.INK)
                g.setTintMode(PorterDuff.Mode.SRC_IN)
                drawInto(Canvas(sym), g, size, 1.45f)
            }
            else -> {
                val cv = Canvas(sym)
                cv.clipPath(android.graphics.Path().apply {
                    addRoundRect(android.graphics.RectF(0f, 0f, size.toFloat(), size.toFloat()), size * 0.2237f, size * 0.2237f, android.graphics.Path.Direction.CW)
                })
                cv.drawBitmap(src, 0f, 0f, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                fill = 0.74f
            }
        }
        // White line: every symbol white. A busy picture
        // (a photo, a gradient, a full square) has no shape of its own, and
        // whitening it gave a plain white blob. Those are turned into a
        // white engraving of the picture instead: its light and dark parts
        // become solid and see-through white, so you still see the design.
        if (!keepColour) {
            val blob = coverage(sym) > 0.5f
            if (blob) {
                sym.recycle()
                val t = tonal(src, size)
                src.recycle()
                return centred(t, size, 0.74f)
            }
            src.recycle()
            val w = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            Canvas(w).drawBitmap(sym, 0f, 0f, android.graphics.Paint().apply {
                colorFilter = android.graphics.PorterDuffColorFilter(Palette.INK, PorterDuff.Mode.SRC_IN)
            })
            sym.recycle()
            return centred(w, size, fill)
        }
        src.recycle()
        return centred(sym, size, fill)
    }

    /** How much of the symbol's own box is solid (near 1 = a filled square or circle, not a symbol). */
    private fun coverage(b: Bitmap): Float {
        val w = b.width
        val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        var l = w
        var t = h
        var r = -1
        var bt = -1
        for (y in 0 until h) for (x in 0 until w) {
            if (android.graphics.Color.alpha(px[y * w + x]) > 50) {
                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                if (y > bt) bt = y
            }
        }
        if (r < l || bt < t) return 0f
        var solid = 0
        var all = 0
        for (y in t..bt) for (x in l..r) {
            all++
            if (android.graphics.Color.alpha(px[y * w + x]) > 150) solid++
        }
        // Fills most of its box and the box is most of the icon: a blob.
        val big = (r - l + 1) * (bt - t + 1) > w * h * 0.45f
        return if (big && all > 0) solid.toFloat() / all else 0f
    }

    /**
     * A white engraving of a busy icon: brightness becomes white, darkness
     * becomes see-through (flipped when the design is dark on light), the
     * contrast stretched so the design reads, and the square's outer edge
     * faded away so it doesn't come out as a box.
     */
    private fun tonal(src: Bitmap, size: Int): Bitmap {
        val px = IntArray(size * size)
        src.getPixels(px, 0, size, 0, 0, size, size)
        val half = size / 2f
        val lums = ArrayList<Int>(px.size / 4)
        var edgeSum = 0.0
        var edgeN = 0
        var midSum = 0.0
        var midN = 0
        for (n in px.indices step 3) {
            val p = px[n]
            if (android.graphics.Color.alpha(p) < 160) continue
            val l = luma(p).toInt()
            lums += l
            val x = n % size - half
            val y = n / size - half
            val r = maxOf(kotlin.math.abs(x), kotlin.math.abs(y)) / half
            if (r > 0.72f && r < 0.86f) { edgeSum += l; edgeN++ }
            if (r < 0.32f) { midSum += l; midN++ }
        }
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        if (lums.isEmpty()) return out
        lums.sort()
        var lo = lums[(lums.size * 0.08f).toInt()].toFloat()
        var hi = lums[(lums.size * 0.92f).toInt().coerceAtMost(lums.size - 1)].toFloat()
        if (hi - lo < 24f) {
            val m = (hi + lo) / 2f
            lo = m - 12f
            hi = m + 12f
        }
        // The design is whatever stands out from the edge: brighter or darker than it.
        val invert = edgeN > 0 && midN > 0 && edgeSum / edgeN > midSum / midN
        val o = IntArray(size * size)
        val ink = Palette.INK
        for (n in px.indices) {
            val p = px[n]
            val a = android.graphics.Color.alpha(p)
            if (a == 0) continue
            var t = ((luma(p).toFloat() - lo) / (hi - lo)).coerceIn(0f, 1f)
            if (invert) t = 1f - t
            t = ((t - 0.28f) / 0.5f).coerceIn(0f, 1f)
            t = t * t * (3 - 2 * t)
            val x = n % size - half
            val y = n / size - half
            val r = maxOf(kotlin.math.abs(x), kotlin.math.abs(y)) / half
            val edge = 1f - ((r - 0.7f) / 0.2f).coerceIn(0f, 1f)
            val alpha = (t * edge * a).toInt()
            if (alpha <= 4) continue
            o[n] = android.graphics.Color.argb(alpha, android.graphics.Color.red(ink), android.graphics.Color.green(ink), android.graphics.Color.blue(ink))
        }
        out.setPixels(o, 0, size, 0, 0, size, size)
        return out
    }

    /**
     * Makes a symbol look like it's made of glass, the way iOS 26 draws its
     * icon layers: a soft shadow under it for depth, light catching its top
     * edge (a bright sheen fading down), and a slightly darker bottom.
     */
    private fun glassy(sym: Bitmap): Bitmap {
        val n = sym.width
        val out = Bitmap.createBitmap(n, sym.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        // Depth: a soft shadow just under the symbol.
        val alpha = sym.extractAlpha()
        val sh = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(90, 0, 0, 0)
            maskFilter = android.graphics.BlurMaskFilter(n * 0.035f, android.graphics.BlurMaskFilter.Blur.NORMAL)
        }
        c.drawBitmap(alpha, 0f, n * 0.022f, sh)
        alpha.recycle()
        // The symbol itself in its own layer, so the light only lands on it.
        val layer = c.saveLayer(null, null)
        c.drawBitmap(sym, 0f, 0f, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        val light = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.LinearGradient(
                0f, n * 0.2f, 0f, n * 0.8f,
                intArrayOf(android.graphics.Color.argb(95, 255, 255, 255), android.graphics.Color.argb(0, 255, 255, 255), android.graphics.Color.argb(55, 0, 0, 0)),
                floatArrayOf(0f, 0.55f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
            xfermode = android.graphics.PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
        }
        c.drawRect(0f, 0f, n.toFloat(), sym.height.toFloat(), light)
        c.restoreToCount(layer)
        sym.recycle()
        return out
    }

    /** Centres a symbol and scales it so its longest side is [fill] of the icon. */
    private fun centred(sym: Bitmap, size: Int, fill: Float): Bitmap {
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val box = bounds(sym) ?: return sym
        val longest = maxOf(box.width(), box.height()).toFloat().coerceAtLeast(1f)
        val scale = (size * fill / longest).coerceIn(0.5f, 1.8f)
        val m = android.graphics.Matrix().apply {
            postTranslate(-box.exactCenterX(), -box.exactCenterY())
            postScale(scale, scale)
            postTranslate(size / 2f, size / 2f)
        }
        Canvas(out).drawBitmap(sym, m, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG))
        sym.recycle()
        return out
    }

    /** The box around everything that isn't (nearly) transparent. */
    private fun bounds(b: Bitmap): android.graphics.Rect? {
        val w = b.width
        val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        var l = w
        var t = h
        var r = -1
        var bt = -1
        for (y in 0 until h) for (x in 0 until w) {
            if (android.graphics.Color.alpha(px[y * w + x]) > 50) {
                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                if (y > bt) bt = y
            }
        }
        return if (r < l || bt < t) null else android.graphics.Rect(l, t, r + 1, bt + 1)
    }

    private fun median(list: List<Int>): Int {
        if (list.isEmpty()) return android.graphics.Color.WHITE
        val r = list.map { android.graphics.Color.red(it) }.sorted()[list.size / 2]
        val g = list.map { android.graphics.Color.green(it) }.sorted()[list.size / 2]
        val b = list.map { android.graphics.Color.blue(it) }.sorted()[list.size / 2]
        return android.graphics.Color.rgb(r, g, b)
    }

    private fun dist(a: Int, b: Int): Double {
        val dr = (android.graphics.Color.red(a) - android.graphics.Color.red(b)).toDouble()
        val dg = (android.graphics.Color.green(a) - android.graphics.Color.green(b)).toDouble()
        val db = (android.graphics.Color.blue(a) - android.graphics.Color.blue(b)).toDouble()
        return Math.sqrt(dr * dr * 0.3 + dg * dg * 0.59 + db * db * 0.11) * 1.6
    }

    private fun luma(c: Int) = (android.graphics.Color.red(c) * 0.3 + android.graphics.Color.green(c) * 0.59 + android.graphics.Color.blue(c) * 0.11)

    private fun sat(c: Int): Float {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(c, hsv)
        return hsv[1]
    }

    private fun drawInto(c: Canvas, d: Drawable, size: Int, scale: Float) {
        val extra = ((scale - 1f) * size / 2f).toInt()
        val old = android.graphics.Rect(d.bounds)
        d.setBounds(-extra, -extra, size + extra, size + extra)
        d.draw(c)
        d.bounds = old
    }

    private fun draw(d: Drawable, size: Int, scale: Float): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawInto(Canvas(bmp), d, size, scale)
        return bmp
    }

    /** Average colour of a drawable's visible pixels. */
    private fun average(d: Drawable): Int {
        val s = 16
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val old = android.graphics.Rect(d.bounds)
        d.setBounds(0, 0, s, s)
        d.draw(Canvas(b))
        d.bounds = old
        var r = 0L
        var g = 0L
        var bl = 0L
        var n = 0L
        for (y in 0 until s) for (x in 0 until s) {
            val p = b.getPixel(x, y)
            if (android.graphics.Color.alpha(p) < 128) continue
            r += android.graphics.Color.red(p)
            g += android.graphics.Color.green(p)
            bl += android.graphics.Color.blue(p)
            n++
        }
        b.recycle()
        if (n == 0L) return Palette.SILVER
        return android.graphics.Color.rgb((r / n).toInt(), (g / n).toInt(), (bl / n).toInt())
    }

    /** Keeps the hue, lifts it so it glows on a dark tile (white stays white). */
    private fun brightOnBlack(c: Int): Int {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(c, hsv)
        if (hsv[1] < 0.18f) return Palette.INK
        hsv[1] = hsv[1].coerceIn(0.42f, 0.88f)
        hsv[2] = hsv[2].coerceAtLeast(0.92f)
        return android.graphics.Color.HSVToColor(hsv)
    }

    /** Reads <monochrome> from the app's adaptive-icon XML (skins sometimes hide it). */
    private fun monochromeFromXml(ctx: Context, app: App): Drawable? {
        val pm = ctx.packageManager
        val ai = try {
            if (android.os.Build.VERSION.SDK_INT >= 31) app.info.activityInfo else null
        } catch (_: Throwable) {
            null
        }
        val res = try {
            pm.getResourcesForApplication(app.info.applicationInfo)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        val iconRes = (ai?.iconResource ?: 0).takeIf { it != 0 } ?: app.info.applicationInfo.icon
        if (iconRes == 0) return null
        return try {
            val parser = res.getXml(iconRes)
            var drawable: Drawable? = null
            var event = parser.eventType
            var inAdaptive = false
            while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    if (parser.name == "adaptive-icon") inAdaptive = true
                    if (inAdaptive && parser.name == "monochrome") {
                        val id = parser.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "drawable", 0)
                        if (id != 0) drawable = res.getDrawable(id, null)
                        break
                    }
                }
                event = parser.next()
            }
            parser.close()
            drawable
        } catch (_: Exception) {
            null
        }
    }
}
