package com.mattgeorge.tincan

import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.concurrent.Executors

/**
 * Choose the app to capture: "Playing now" (apps with an active media session, needs notification
 * access), then "Recent" (apps chosen in Tin Can before), then a search box over all apps, all
 * with their icons. Picking one saves it ([AppSettings.setSelectedApp]) and closes the screen.
 */
class AppPickerActivity : AppCompatActivity() {

    /** An app with its icon, loaded off the main thread. */
    private class Entry(val app: LaunchableApp, val icon: Drawable?)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var listView: ListView
    private lateinit var sections: View
    private lateinit var playingList: LinearLayout
    private lateinit var playingEmpty: TextView
    private lateinit var recentHeader: View
    private lateinit var recentList: LinearLayout
    private lateinit var search: EditText
    private lateinit var allStatus: TextView

    private var all: List<Entry> = cache
    private var shown: List<Entry> = emptyList()
    private var query = ""
    private var chosen: String? = null

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
            bind(v, shown[position], null)
            return v
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_app_picker)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById<View>(R.id.pickerRoot)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        findViewById<View>(R.id.pickerBack).setOnClickListener { finish() }
        chosen = AppSettings.selectedApp(this)

        listView = findViewById(R.id.appList)
        val header = LayoutInflater.from(this).inflate(R.layout.header_app_picker, listView, false)
        sections = header.findViewById(R.id.pickerSections)
        playingList = header.findViewById(R.id.playingList)
        playingEmpty = header.findViewById(R.id.playingEmpty)
        recentHeader = header.findViewById(R.id.recentHeader)
        recentList = header.findViewById(R.id.recentList)
        search = header.findViewById(R.id.searchField)
        allStatus = header.findViewById(R.id.allStatus)
        listView.addHeaderView(header, null, false)
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            val i = position - listView.headerViewsCount
            shown.getOrNull(i)?.let { pick(it.app) }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString()?.trim().orEmpty()
                render()
            }
        })
        playingEmpty.setOnClickListener {
            if (!Permissions.notificationAccessOn(this)) startActivity(SetupActivity.intent(this, SetupActivity.STEP_ACCESS))
        }

        render()
        load()
    }

    override fun onResume() {
        super.onResume()
        SourceSessionWatcher.refresh() // back from setup, maybe with notification access
        render()
    }

    /** (Re)load the app list with icons; the cached list from last time shows meanwhile. */
    private fun load() {
        val pm = packageManager
        val own = packageName
        loader.execute {
            val loaded = try {
                LaunchableApp.loadAll(pm, own).map { app ->
                    val icon = try {
                        pm.getApplicationIcon(app.packageName)
                    } catch (e: Exception) {
                        null
                    }
                    Entry(app, icon)
                }
            } catch (e: Exception) {
                Log.e(TAG, "app list failed: ${e.message}", e)
                null
            }
            main.post {
                if (loaded == null || isDestroyed) return@post
                cache = loaded
                all = loaded
                render()
            }
        }
    }

    private fun render() {
        val searching = query.isNotEmpty()
        sections.visibility = if (searching) View.GONE else View.VISIBLE
        if (!searching) renderSections()

        shown = if (searching) all.filter { it.app.label.contains(query, ignoreCase = true) } else all
        allStatus.visibility = View.VISIBLE
        allStatus.text = when {
            all.isEmpty() -> getString(R.string.app_picker_loading)
            shown.isEmpty() -> getString(R.string.app_picker_no_results)
            else -> {
                allStatus.visibility = View.GONE
                ""
            }
        }
        adapter.notifyDataSetChanged()
    }

    private fun renderSections() {
        val byPackage = all.associateBy { it.app.packageName }

        // Playing now: apps with a media session, playing ones first.
        playingList.removeAllViews()
        val active = SourceSessionWatcher.activePackages().mapNotNull { byPackage[it] }
        for (e in active) {
            val playing = SourceSessionWatcher.isPackagePlaying(e.app.packageName)
            addRow(playingList, e, getString(if (playing) R.string.app_playing else R.string.app_picker_paused))
        }
        playingEmpty.visibility = if (active.isEmpty()) View.VISIBLE else View.GONE
        playingEmpty.text = getString(
            if (Permissions.notificationAccessOn(this)) R.string.app_picker_nothing_playing else R.string.app_picker_no_access,
        )
        playingEmpty.isClickable = !Permissions.notificationAccessOn(this)

        // Recent: chosen in Tin Can before (still installed), minus what's already under Playing now.
        recentList.removeAllViews()
        val activeSet = active.map { it.app.packageName }.toSet()
        val recent = AppSettings.recentApps(this).filter { it !in activeSet }.mapNotNull { byPackage[it] }
        recent.forEach { addRow(recentList, it, null) }
        val showRecent = recent.isNotEmpty()
        recentHeader.visibility = if (showRecent) View.VISIBLE else View.GONE
        recentList.visibility = if (showRecent) View.VISIBLE else View.GONE
    }

    private fun addRow(parent: LinearLayout, e: Entry, sub: String?) {
        val v = LayoutInflater.from(this).inflate(R.layout.item_app, parent, false)
        bind(v, e, sub)
        v.setOnClickListener { pick(e.app) }
        parent.addView(v)
    }

    private fun bind(v: View, e: Entry, sub: String?) {
        val icon = v.findViewById<ImageView>(R.id.itemIcon)
        if (e.icon != null) icon.setImageDrawable(e.icon) else icon.setImageResource(R.drawable.ic_apps)
        v.findViewById<TextView>(R.id.itemLabel).text = e.app.label
        v.findViewById<TextView>(R.id.itemSub).apply {
            text = sub
            visibility = if (sub == null) View.GONE else View.VISIBLE
        }
        v.findViewById<View>(R.id.itemCheck).visibility =
            if (e.app.packageName == chosen) View.VISIBLE else View.INVISIBLE
    }

    private fun pick(app: LaunchableApp) {
        Log.i(TAG, "app picked: ${app.label} (${app.packageName})")
        AppSettings.setSelectedApp(this, app.packageName)
        setResult(RESULT_OK)
        finish()
    }

    companion object {
        private const val TAG = "TinCan.Main"
        private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "TinCan-apps") }
        /** Last loaded list, so the picker opens instantly the second time. Main thread. */
        private var cache: List<Entry> = emptyList()
    }
}
