package com.lonerxone.halo.launcher

import android.app.Activity
import android.app.ActivityOptions
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.concurrent.Executors

/**
 * Picks an Android widget, then follows the same steps as Kvaesitso and
 * Launcher3: allocate an id, ask Android for permission to bind it (a system
 * dialog the first time), run the widget's own setup screen if it has one,
 * and hand the id back to the home screen.
 */
class WidgetPickActivity : Activity() {
    private lateinit var host: AppWidgetHost
    private var pendingId = -1
    private var pendingInfo: AppWidgetProviderInfo? = null
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        window.decorView.setBackgroundColor(Color.BLACK)
        window.insetsController?.setSystemBarsAppearance(
            0,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
        )
        host = AppWidgetHost(applicationContext, LauncherActivity.WIDGET_HOST_ID)
        val awm = AppWidgetManager.getInstance(this)
        val providers = try {
            awm.installedProviders
        } catch (_: Exception) {
            emptyList()
        }
        val pm = packageManager
        val adaptive = Prefs.get(this).getInt(Prefs.ADAPTIVE, Palette.ADAPT_OFF) != Palette.ADAPT_OFF
        val cardFill = if (adaptive) Palette.TILE else Color.rgb(17, 17, 19)
        val text2 = if (adaptive) Palette.GREY else Color.rgb(142, 142, 150)
        val cardStroke = Color.argb(16, 255, 255, 255)
        val divider = Color.argb(14, 255, 255, 255)

        val byApp = providers.groupBy { it.provider.packageName }.toList().map { (pkg, list) ->
            val appName = try {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (_: Exception) {
                pkg
            }
            Triple(appName, pkg, list)
        }.sortedBy { it.first.lowercase() }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(28))
        }
        val back = ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            imageTintList = ColorStateList.valueOf(Palette.INK)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(cardFill)
            }
            contentDescription = "Back"
            setOnClickListener { finish() }
        }
        col.addView(back, LinearLayout.LayoutParams(dp(42), dp(42)).apply { bottomMargin = dp(24) })
        col.addView(text(30f, Palette.INK, bold = true).apply {
            text = "Add a widget"
            setPadding(dp(6), 0, dp(6), dp(4))
        })
        col.addView(text(14f, text2, lines = 3).apply {
            text = "Tap a widget to add it to your home screen, then drag any edge or corner to resize it."
            setPadding(dp(6), 0, dp(6), dp(16))
        })

        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun populate(q: String) {
            listBox.removeAllViews()
            var shownAny = false
            for ((appName, _, list) in byApp) {
                val filtered = if (q.isEmpty()) list else list.filter {
                    appName.lowercase().contains(q) || it.loadLabel(pm).orEmpty().lowercase().contains(q)
                }
                if (filtered.isEmpty()) continue
                shownAny = true
                listBox.addView(text(13f, text2, bold = true).apply {
                    text = appName
                    setPadding(dp(20), dp(20), dp(20), dp(8))
                })
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = round(cardFill, dpf(24f)).apply { setStroke(dp(1), cardStroke) }
                }
                filtered.forEachIndexed { idx, info ->
                    if (idx > 0) card.addView(View(this).apply { setBackgroundColor(divider) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                        marginStart = dp(20)
                        marginEnd = dp(20)
                    })
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(16), dp(12), dp(16), dp(12))
                        setOnClickListener { pick(info) }
                    }
                    val preview = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        background = round(Color.argb(26, 255, 255, 255), dpf(12f))
                        setPadding(dp(4), dp(4), dp(4), dp(4))
                    }
                    row.addView(preview, LinearLayout.LayoutParams(dp(84), dp(64)))
                    io.execute {
                        val d = try {
                            info.loadPreviewImage(this, 0) ?: info.loadIcon(this, 0)
                        } catch (_: Exception) {
                            null
                        }
                        runOnUiThread { if (!isDestroyed && !isFinishing) preview.setImageDrawable(d) }
                    }
                    val texts = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(14), 0, 0, 0)
                    }
                    texts.addView(text(15f, Palette.INK, bold = true, lines = 2).apply { text = info.loadLabel(pm) })
                    val d = resources.displayMetrics.density
                    val cells = "${((info.minWidth / d + 30) / 70).toInt().coerceAtLeast(1)} × ${((info.minHeight / d + 30) / 70).toInt().coerceAtLeast(1)}"
                    texts.addView(text(12.5f, text2).apply {
                        text = cells
                        setPadding(0, dp(3), 0, 0)
                    })
                    row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    card.addView(row)
                }
                listBox.addView(card)
            }
            if (!shownAny) {
                listBox.addView(text(14f, text2).apply {
                    text = if (byApp.isEmpty()) "No widgets found on this phone." else "No matching widgets."
                    gravity = Gravity.CENTER
                    setPadding(0, dp(32), 0, dp(32))
                })
            }
        }

        val searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(10), 0)
            background = round(cardFill, dpf(24f)).apply { setStroke(dp(1), cardStroke) }
        }
        searchBox.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            imageTintList = ColorStateList.valueOf(text2)
        }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) })
        val clearBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            imageTintList = ColorStateList.valueOf(text2)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            visibility = View.GONE
            contentDescription = "Clear search"
        }
        val field = EditText(this).apply {
            hint = "Search widgets"
            setHintTextColor(text2)
            setTextColor(Palette.INK)
            textSize = 15f
            background = null
            isSingleLine = true
            setPadding(0, 0, 0, 0)
        }
        clearBtn.setOnClickListener { field.setText("") }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                val q = e?.toString().orEmpty().trim().lowercase()
                clearBtn.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                populate(q)
            }
        })
        searchBox.addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        searchBox.addView(clearBtn, LinearLayout.LayoutParams(dp(34), dp(34)))
        col.addView(searchBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { bottomMargin = dp(4) })
        col.addView(listBox)
        populate("")

        val scroll = ScrollView(this).apply {
            // Fades out at the edges instead of cutting things off.
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength((32 * resources.displayMetrics.density).toInt())
            isFillViewport = true
            setBackgroundColor(Color.BLACK)
            addView(col)
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(0, b.top, 0, b.bottom)
                insets
            }
        }
        setContentView(scroll)
    }

    private fun pick(info: AppWidgetProviderInfo) {
        val awm = AppWidgetManager.getInstance(this)
        val id = host.allocateAppWidgetId()
        pendingId = id
        pendingInfo = info
        val ok = try {
            awm.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null)
        } catch (_: Exception) {
            false
        }
        if (ok) {
            configure(info, id)
        } else {
            val i = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_BIND)
        }
    }

    private fun configure(info: AppWidgetProviderInfo, id: Int) {
        if (info.configure != null) {
            val opts = if (Build.VERSION.SDK_INT >= 34) {
                ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()
            } else {
                null
            }
            try {
                host.startAppWidgetConfigureActivityForResult(this, id, 0, REQ_CONFIGURE, opts)
                return
            } catch (_: Exception) {
            }
        }
        done(id)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val id = pendingId
        when (requestCode) {
            REQ_BIND -> if (resultCode == RESULT_OK) {
                val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(id) ?: pendingInfo
                if (info != null) configure(info, id) else cancel(id)
            } else {
                cancel(id)
            }
            REQ_CONFIGURE -> if (resultCode == RESULT_OK) done(id) else cancel(id)
        }
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    private fun done(id: Int) {
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        finish()
    }

    private fun cancel(id: Int) {
        try {
            host.deleteAppWidgetId(id)
        } catch (_: Exception) {
        }
        pendingId = -1
    }

    companion object {
        private const val REQ_BIND = 1
        private const val REQ_CONFIGURE = 2
    }
}
