package com.lonerxone.halo.launcher

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/** Choose apps for the dock, favourites or the hidden list, with recycled rows. */
class PickAppsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        val key = intent.getStringExtra("key") ?: Prefs.HIDDEN
        val max = intent.getIntExtra("max", 0)
        val title = intent.getStringExtra("title") ?: when (key) {
            Prefs.DOCK -> "Dock apps"
            Prefs.FAVORITES -> "Favourites"
            else -> "Hidden apps"
        }
        val folder = key.startsWith("fapps_")
        val chosen = Prefs.list(this, key)
        val apps = AppRepo.apps

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(14))
        }
        header.addView(text(30f, Palette.INK, bold = true).apply { text = title })
        header.addView(text(13.5f, Palette.WHITE70, lines = 2).apply {
            text = when {
                folder -> "Tick the apps that belong in this folder."
                max > 0 -> "Pick up to $max, in the order you want them."
                else -> "Hidden apps leave the app list and home screen; search still finds them."
            }
            setPadding(0, dp(4), 0, 0)
        })

        val adapter = object : BaseAdapter() {
            override fun getCount() = apps.size
            override fun getItem(position: Int) = apps[position]
            override fun getItemId(position: Int) = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val a = apps[position]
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
                        setPadding(dp(20), dp(8), dp(20), dp(8))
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
                        if (max > 0 && chosen.size >= max) {
                            b.isChecked = false
                            Toast.makeText(this@PickAppsActivity, "Up to $max apps", Toast.LENGTH_SHORT).show()
                            return@setOnCheckedChangeListener
                        }
                        if (a.key !in chosen) chosen.add(a.key)
                    } else {
                        chosen.remove(a.key)
                    }
                    Prefs.setList(this@PickAppsActivity, key, chosen)
                }
                row.setOnClickListener { cb.toggle() }
                return row
            }
        }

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

    private class Holder(val icon: AppIconView, val label: TextView, val cb: CheckBox)
}
