package io.github.soulteary.farpad

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ResolveInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/** Application launcher shown only on the selected secondary display. */
class DeskActivity : Activity() {
    private companion object {
        const val INK = 0xff143a40.toInt()
    }

    private val apps = ArrayList<Entry>()
    private val matches = ArrayList<Entry>()
    private lateinit var search: EditText
    private lateinit var adapter: AppGrid
    private var displayId = Display.INVALID_DISPLAY
    private val applyMode = Runnable {
        setMode(if (onExternalDisplay()) ExternalModes.preferredMode(display) else 0)
    }

    public override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val currentId = display?.displayId ?: Display.INVALID_DISPLAY
        displayId = state?.getInt("display", currentId) ?: currentId
        if (!onExternalDisplay()) {
            finishAndRemoveTask()
            return
        }

        window.statusBarColor = 0xff173f45.toInt()
        window.navigationBarColor = 0xff173f45.toInt()
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(12))
            setBackgroundColor(0xfff0f5f3.toInt())
            isFocusableInTouchMode = true
        }
        setContentView(page)

        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val title = TextView(this).apply {
            text = "应用"
            setTextColor(INK)
            textSize = 26f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        search = EditText(this).apply {
            id = android.R.id.input
            hint = "搜索应用"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            showSoftInputOnFocus = false
            setTextColor(INK)
            backgroundTintList = ColorStateList.valueOf(0xff43796f.toInt())
        }
        header.addView(search, LinearLayout.LayoutParams(0, -2, 2f))
        page.addView(header)

        val grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(132)
            horizontalSpacing = dp(10)
            verticalSpacing = dp(10)
            setPadding(0, dp(14), 0, dp(14))
            clipToPadding = false
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
        }
        val empty = TextView(this).apply {
            text = "没有匹配的应用"
            setPadding(0, dp(18), 0, 0)
        }
        page.addView(empty)
        page.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        grid.emptyView = empty
        adapter = AppGrid()
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, index, _ -> open(matches[index]) }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = filter()
            override fun afterTextChanged(text: Editable?) {}
        })
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putInt("display", displayId)
    }

    private fun onExternalDisplay(): Boolean {
        val current = display ?: return false
        return DeskService.eligible(current) && current.displayId == displayId
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        applyMode.run()
        if (!onExternalDisplay()) finishAndRemoveTask()
    }

    private fun setMode(modeId: Int) {
        val params = window.attributes
        if (params.preferredDisplayModeId != modeId) {
            params.preferredDisplayModeId = modeId
            window.attributes = params
        }
    }

    override fun onStart() {
        super.onStart()
        ExternalModes.watch(applyMode)
        applyMode.run()
    }

    override fun onStop() {
        ExternalModes.unwatch(applyMode)
        if (DeskService.eligible(getSystemService(DisplayManager::class.java).getDisplay(displayId))) {
            DesktopRecovery.current.hidden(displayId)
        }
        super.onStop()
    }

    override fun onBackPressed() {
        DesktopRecovery.current.closed(displayId)
        super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        val current = display
        if (current == null || !onExternalDisplay()) {
            finishAndRemoveTask()
            return
        }
        DesktopRecovery.current.shown(MainActivity.screen(current))
        val pm = packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = pm.queryIntentActivities(query, 0)
        infos.sortWith(ResolveInfo.DisplayNameComparator(pm))
        apps.clear()
        for (info in infos) {
            if (info.activityInfo.exported && info.activityInfo.packageName != packageName) {
                apps.add(Entry(info, info.loadLabel(pm).toString()))
            }
        }
        filter()
    }

    private fun filter() {
        val term = search.text.toString().trim { it <= ' ' }.lowercase(Locale.ROOT)
        matches.clear()
        for (app in apps) {
            if (app.label.lowercase(Locale.ROOT).contains(term) ||
                app.info.activityInfo.packageName.lowercase(Locale.ROOT).contains(term)
            ) {
                matches.add(app)
            }
        }
        adapter.notifyDataSetChanged()
    }

    private fun open(app: Entry) {
        if (!onExternalDisplay()) return
        val activity = app.info.activityInfo
        val intent = Intent.makeMainActivity(ComponentName(activity.packageName, activity.name))
        try {
            if (getSystemService(ActivityManager::class.java).isActivityStartAllowedOnDisplay(this, displayId, intent)) {
                startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle())
                DesktopRecovery.current.hidden(displayId)
                return
            }
        } catch (e: RuntimeException) {
            // The package or display can disappear between resolving and starting.
            if (e !is ActivityNotFoundException && e !is SecurityException && e !is IllegalArgumentException) throw e
        }
        Toast.makeText(this, "无法在此外屏打开「" + app.label + "」", Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int) = Math.round(value * resources.displayMetrics.density)

    private class Entry(val info: ResolveInfo, val label: String)

    private inner class AppGrid : BaseAdapter() {
        override fun getCount() = matches.size
        override fun getItem(index: Int) = matches[index]
        override fun getItemId(index: Int) = index.toLong()

        override fun getView(index: Int, recycled: View?, parent: ViewGroup): View {
            val tile = recycled as LinearLayout? ?: LinearLayout(this@DeskActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(10), dp(6), dp(8))
                minimumHeight = dp(90)
                background = GradientDrawable().apply {
                    setColor(0xffffffff.toInt())
                    cornerRadius = dp(12).toFloat()
                }
                addView(ImageView(this@DeskActivity), dp(36), dp(36))
                val name = TextView(this@DeskActivity).apply {
                    gravity = Gravity.CENTER
                    setTextColor(INK)
                    textSize = 15f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                addView(name)
            }
            val app = getItem(index)
            (tile.getChildAt(0) as ImageView).setImageDrawable(app.info.loadIcon(packageManager))
            (tile.getChildAt(1) as TextView).text = app.label
            return tile
        }
    }
}
