package com.lonerxone.halo.launcher

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/** Choose apps for the dock, favourites, folders or hidden list, in Halo's settings style with live search. */
class PickAppsActivity : Activity() {
    private val appsListener: () -> Unit = {
        if (!isFinishing && !isDestroyed) refreshFilter()
    }
    private var registered = false
    private var query = ""
    private var shown: List<App> = emptyList()
    private var adapterRef: BaseAdapter? = null
    private var countChip: TextView? = null
    private var maxCount = 0
    private lateinit var chosen: MutableList<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        window.decorView.setBackgroundColor(Color.BLACK)
        window.insetsController?.setSystemBarsAppearance(
            0,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
        )
        val key = intent.getStringExtra("key") ?: Prefs.HIDDEN
        maxCount = intent.getIntExtra("max", 0)
        val title = intent.getStringExtra("title") ?: when (key) {
            Prefs.DOCK -> "Dock apps"
            Prefs.FAVORITES -> "Favourites"
            else -> "Hidden apps"
        }
        val folder = key.startsWith("fapps_")
        chosen = Prefs.list(this, key)
        if (AppRepo.apps.isEmpty()) {
            registered = true
            AppRepo.addListener(appsListener)
            AppRepo.load(this)
        }
        shown = AppRepo.apps

        val adaptive = Prefs.get(this).getInt(Prefs.ADAPTIVE, Palette.ADAPT_OFF) != Palette.ADAPT_OFF
        val cardFill = if (adaptive) Palette.TILE else Color.rgb(17, 17, 19)
        val text2 = if (adaptive) Palette.GREY else Color.rgb(142, 142, 150)
        val stroke = Color.argb(16, 255, 255, 255)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val top = FrameLayout(this)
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
        top.addView(back, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.START or Gravity.CENTER_VERTICAL))
        countChip = text(12.5f, Palette.INK, bold = true).apply {
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = round(cardFill, dpf(14f)).apply { setStroke(dp(1), stroke) }
        }
        top.addView(countChip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL))
        header.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply { bottomMargin = dp(24) })
        header.addView(text(30f, Palette.INK, bold = true).apply {
            text = title
            setPadding(dp(6), 0, dp(6), 0)
        })
        header.addView(text(14f, text2, lines = 2).apply {
            text = when {
                folder -> "Tick the apps that belong in this folder."
                maxCount > 0 -> "Pick up to $maxCount, in the order you want them."
                else -> "Hidden apps leave the app list and home screen; search still finds them."
            }
            setPadding(dp(6), dp(4), dp(6), dp(16))
        })

        // Halo style search bar with clear button.
        val searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(10), 0)
            background = round(cardFill, dpf(24f)).apply { setStroke(dp(1), stroke) }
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
            hint = "Search apps"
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
                query = e?.toString().orEmpty().trim().lowercase()
                clearBtn.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
                refreshFilter()
            }
        })
        searchBox.addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        searchBox.addView(clearBtn, LinearLayout.LayoutParams(dp(34), dp(34)))
        header.addView(searchBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        updateCount()

        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(position: Int) = shown[position]
            override fun getItemId(position: Int) = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val a = shown[position]
                val row: LinearLayout
                val icon: AppIconView
                val label: TextView
                val cb: CheckBox
                if (convertView is LinearLayout && convertView.tag is Holder) {
                    row = convertView
                    val h = row.tag as Holder
                    icon = h.icon
                    label = h.label
                    cb = h.cb
                    icon.rebind(a)
                } else {
                    row = LinearLayout(this@PickAppsActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(20), dp(10), dp(20), dp(10))
                        setBackgroundColor(Color.BLACK)
                    }
                    icon = AppIconView(this@PickAppsActivity, a, 38, false, liveGlass = false)
                    label = text(15.5f, Palette.INK, bold = true).apply { setPadding(dp(12), 0, 0, 0) }
                    cb = CheckBox(this@PickAppsActivity).apply { buttonTintList = ColorStateList.valueOf(Palette.INK) }
                    row.addView(icon, LinearLayout.LayoutParams(dp(50), dp(42)))
                    row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(cb)
                    row.tag = Holder(icon, label, cb)
                }
                label.text = a.label
                cb.setOnCheckedChangeListener(null)
                cb.isChecked = a.key in chosen
                cb.setOnCheckedChangeListener { b, on ->
                    if (on) {
                        if (maxCount > 0 && chosen.size >= maxCount) {
                            b.isChecked = false
                            Toast.makeText(this@PickAppsActivity, "Up to $maxCount apps", Toast.LENGTH_SHORT).show()
                            return@setOnCheckedChangeListener
                        }
                        if (a.key !in chosen) chosen.add(a.key)
                    } else {
                        chosen.remove(a.key)
                    }
                    Prefs.setList(this@PickAppsActivity, key, chosen)
                    updateCount()
                }
                row.setOnClickListener { cb.toggle() }
                return row
            }
        }
        adapterRef = adapter

        val list = ListView(this).apply {
            setBackgroundColor(Color.BLACK)
            divider = android.graphics.drawable.ColorDrawable(Color.argb(14, 255, 255, 255))
            dividerHeight = 1
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(32))
            clipToPadding = false
            addHeaderView(header, null, false)
            this.adapter = adapter
            setOnApplyWindowInsetsListener { v: View, insets: WindowInsets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(0, b.top, 0, b.bottom + dp(20))
                insets
            }
        }
        setContentView(list)
    }

    private fun refreshFilter() {
        shown = if (query.isEmpty()) AppRepo.apps else AppRepo.apps.filter { it.label.lowercase().contains(query) }
        adapterRef?.notifyDataSetChanged()
    }

    private fun updateCount() {
        countChip?.text = if (maxCount > 0) "${chosen.size} of $maxCount" else "${chosen.size} chosen"
    }

    override fun onDestroy() {
        if (registered) AppRepo.removeListener(appsListener)
        super.onDestroy()
    }

    private class Holder(val icon: AppIconView, val label: TextView, val cb: CheckBox)
}
