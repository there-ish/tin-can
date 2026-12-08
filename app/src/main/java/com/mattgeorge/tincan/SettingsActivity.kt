package com.mattgeorge.tincan

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Simple settings screen. Changes apply straight away (running capture listens to the prefs). */
class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById<View>(R.id.settingsRoot)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        findViewById<View>(R.id.settingsBack).setOnClickListener { finish() }

        findViewById<SwitchCompat>(R.id.backgroundVolumeSwitch).apply {
            isChecked = AppSettings.backgroundVolumeKeys(this@SettingsActivity)
            setOnCheckedChangeListener { _, on -> AppSettings.setBackgroundVolumeKeys(this@SettingsActivity, on) }
        }
        findViewById<SwitchCompat>(R.id.mutePhoneSwitch).apply {
            isChecked = AppSettings.mutePhoneWhileCasting(this@SettingsActivity)
            setOnCheckedChangeListener { _, on -> AppSettings.setMutePhoneWhileCasting(this@SettingsActivity, on) }
        }
    }
}
