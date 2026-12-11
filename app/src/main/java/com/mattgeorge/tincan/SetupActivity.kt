package com.mattgeorge.tincan

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * First-run setup, one step per screen: notifications, notification access, local network.
 * The checklist on top ticks each step off as it's granted. Shown by [MainActivity] until it has
 * been gone through once; after that the main screen's "Setup isn't finished" note reopens it at
 * the first missing step. Every step can be skipped: casting works without notification access
 * (no track info), and Android asks for local network access again when it's needed.
 */
class SetupActivity : AppCompatActivity() {

    private enum class Step(val label: Int) {
        NOTIFICATIONS(R.string.setup_step_notifications),
        ACCESS(R.string.setup_step_access),
        NETWORK(R.string.setup_step_network),
    }

    private var index = 0
    /** Permission steps the system refused to ask again for (denied twice / "don't ask again"). */
    private val blocked = mutableSetOf<Step>()
    /** The user went to the notification access screen and came back without turning it on. */
    private var accessAttempted = false
    private var helpOpen = false

    private lateinit var stepRows: List<View>
    private lateinit var counter: TextView
    private lateinit var title: TextView
    private lateinit var body: TextView
    private lateinit var note: View
    private lateinit var action: Button
    private lateinit var status: TextView
    private lateinit var helpLink: TextView
    private lateinit var helpBox: View
    private lateinit var skip: Button
    private lateinit var next: Button

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            val step = Step.entries[index]
            Log.i(TAG, "setup: ${step.name} permission ${if (ok) "granted" else "denied"}")
            val permission = permissionFor(step)
            if (!ok && permission != null && !ActivityCompat.shouldShowRequestPermissionRationale(this, permission)) {
                blocked += step // Android won't show the dialog again: send them to Settings instead
            }
            render()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById<View>(R.id.setupRoot)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        counter = findViewById(R.id.stepCounter)
        title = findViewById(R.id.stepTitle)
        body = findViewById(R.id.stepBody)
        note = findViewById(R.id.stepNote)
        action = findViewById(R.id.stepAction)
        status = findViewById(R.id.stepStatus)
        helpLink = findViewById(R.id.helpLink)
        helpBox = findViewById(R.id.helpBox)
        skip = findViewById(R.id.stepSkip)
        next = findViewById(R.id.stepNext)

        val list = findViewById<LinearLayout>(R.id.stepList)
        stepRows = Step.entries.map { step ->
            LayoutInflater.from(this).inflate(R.layout.item_setup_step, list, false).also {
                it.findViewById<TextView>(R.id.stepLabel).setText(step.label)
                it.findViewById<TextView>(R.id.stepNumber).text = String.format(java.util.Locale.getDefault(), "%d", step.ordinal + 1)
                list.addView(it)
            }
        }

        index = savedInstanceState?.getInt(STATE_INDEX)
            ?: intent.getIntExtra(EXTRA_STEP, -1).takeIf { it in Step.entries.indices }
            ?: Step.entries.indexOfFirst { !isDone(it) }.coerceAtLeast(0)
        accessAttempted = savedInstanceState?.getBoolean(STATE_ACCESS_TRIED) ?: false

        action.setOnClickListener { act() }
        next.setOnClickListener { advance() }
        skip.setOnClickListener { advance() }
        helpLink.setOnClickListener {
            helpOpen = !helpOpen
            render()
        }
        findViewById<View>(R.id.helpAppInfo).setOnClickListener { Permissions.openAppInfo(this) }
    }

    override fun onResume() {
        super.onResume()
        // Back from a system screen, maybe with something turned on.
        SourceSessionWatcher.refresh()
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_INDEX, index)
        outState.putBoolean(STATE_ACCESS_TRIED, accessAttempted)
    }

    private fun isDone(step: Step): Boolean = when (step) {
        Step.NOTIFICATIONS -> Permissions.notificationsOn(this)
        Step.ACCESS -> Permissions.notificationAccessOn(this)
        Step.NETWORK -> Permissions.localNetworkOn(this)
    }

    private fun permissionFor(step: Step): String? = when (step) {
        Step.NOTIFICATIONS ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.POST_NOTIFICATIONS else null
        Step.NETWORK -> if (Permissions.localNetworkNeeded) Manifest.permission.ACCESS_LOCAL_NETWORK else null
        Step.ACCESS -> null
    }

    private fun act() {
        val step = Step.entries[index]
        when (step) {
            Step.NOTIFICATIONS -> {
                val p = permissionFor(step)
                // Permission granted but notifications switched off, or the dialog is blocked: Settings.
                if (p == null || Permissions.granted(this, p) || step in blocked) {
                    Permissions.openNotificationSettings(this)
                } else {
                    permissionLauncher.launch(p)
                }
            }
            Step.ACCESS -> {
                accessAttempted = true
                Permissions.openNotificationAccess(this)
            }
            Step.NETWORK -> {
                val p = permissionFor(step) ?: return
                if (step in blocked) Permissions.openAppInfo(this) else permissionLauncher.launch(p)
            }
        }
    }

    private fun advance() {
        if (index < Step.entries.lastIndex) {
            index++
            helpOpen = false
            render()
        } else {
            Log.i(TAG, "setup finished: " + Step.entries.joinToString { "${it.name}=${isDone(it)}" })
            AppSettings.setSetupDone(this)
            finish()
        }
    }

    private fun render() {
        val step = Step.entries[index]
        val done = isDone(step)
        val last = index == Step.entries.lastIndex

        // Checklist: ticks for done steps, the current one outlined in the accent colour.
        Step.entries.forEachIndexed { i, s ->
            val row = stepRows[i]
            val ok = isDone(s)
            row.findViewById<View>(R.id.stepCircle).setBackgroundResource(
                when {
                    ok -> R.drawable.bg_step_done
                    i == index -> R.drawable.bg_step_current
                    else -> R.drawable.bg_step_todo
                },
            )
            row.findViewById<ImageView>(R.id.stepTick).visibility = if (ok) View.VISIBLE else View.GONE
            row.findViewById<TextView>(R.id.stepNumber).visibility = if (ok) View.GONE else View.VISIBLE
            row.findViewById<TextView>(R.id.stepLabel).apply {
                setTypeface(null, if (i == index) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            }
        }

        counter.text = getString(R.string.setup_step_of, index + 1, Step.entries.size)
        note.visibility = View.GONE
        helpLink.visibility = View.GONE
        helpBox.visibility = View.GONE
        when (step) {
            Step.NOTIFICATIONS -> {
                title.setText(R.string.setup_notifications_title)
                body.setText(R.string.setup_notifications_body)
                action.setText(
                    if (step in blocked || permissionFor(step)?.let { Permissions.granted(this, it) } != false) {
                        R.string.open_settings
                    } else {
                        R.string.setup_notifications_button
                    },
                )
                showStatus(done, R.string.setup_notifications_done, R.string.setup_notifications_blocked, step in blocked)
            }
            Step.ACCESS -> {
                title.setText(R.string.notif_access_title)
                body.setText(R.string.notif_access_why)
                action.setText(R.string.setup_access_button)
                if (!done) {
                    note.visibility = View.VISIBLE
                    // Help for the restricted-setting block: open by itself once a try didn't work.
                    helpLink.visibility = View.VISIBLE
                    helpBox.visibility = if (helpOpen || accessAttempted) View.VISIBLE else View.GONE
                }
                showStatus(done, R.string.setup_access_done, 0, false)
            }
            Step.NETWORK -> {
                title.setText(R.string.setup_network_title)
                body.setText(R.string.setup_network_body)
                action.setText(if (step in blocked) R.string.open_settings else R.string.setup_network_button)
                if (!Permissions.localNetworkNeeded) {
                    body.setText(R.string.setup_network_not_needed)
                }
                showStatus(done, R.string.setup_network_done, R.string.setup_network_blocked, step in blocked)
            }
        }
        action.visibility = if (done) View.GONE else View.VISIBLE
        skip.visibility = if (done) View.INVISIBLE else View.VISIBLE
        next.setText(if (last) R.string.setup_done else R.string.setup_next)
    }

    private fun showStatus(done: Boolean, doneText: Int, blockedText: Int, isBlocked: Boolean) {
        when {
            done -> {
                status.visibility = View.VISIBLE
                status.setText(doneText)
                status.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_check_accent, 0, 0, 0)
            }
            isBlocked && blockedText != 0 -> {
                status.visibility = View.VISIBLE
                status.setText(blockedText)
                status.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
            }
            else -> status.visibility = View.GONE
        }
    }

    companion object {
        private const val TAG = "TinCan.Main"
        private const val EXTRA_STEP = "step"
        private const val STATE_INDEX = "index"
        private const val STATE_ACCESS_TRIED = "access_tried"

        /** 0 = notifications, 1 = notification access, 2 = local network. */
        const val STEP_NOTIFICATIONS = 0
        const val STEP_ACCESS = 1
        const val STEP_NETWORK = 2

        fun intent(context: Context, step: Int? = null): Intent =
            Intent(context, SetupActivity::class.java).apply { step?.let { putExtra(EXTRA_STEP, it) } }

        /** First step that isn't done yet, or null if all are. */
        fun firstMissingStep(context: Context): Int? = when {
            !Permissions.notificationsOn(context) -> STEP_NOTIFICATIONS
            !Permissions.notificationAccessOn(context) -> STEP_ACCESS
            !Permissions.localNetworkOn(context) -> STEP_NETWORK
            else -> null
        }
    }
}
