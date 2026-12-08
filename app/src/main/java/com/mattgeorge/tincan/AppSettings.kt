package com.mattgeorge.tincan

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * User settings (SharedPreferences "settings"), shown on [SettingsActivity].
 *
 * The background-volume-keys key changed in stage 4 ("background_volume_keys" -> "bg_volume_keys")
 * so that the new ON default applies even if the old experimental switch was saved as off.
 */
object AppSettings {
    const val KEY_BACKGROUND_VOLUME_KEYS = "bg_volume_keys"
    const val KEY_MUTE_PHONE = "mute_phone_while_casting"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Approach 2: a remote media session takes the volume keys for the Cast device. */
    fun backgroundVolumeKeys(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BACKGROUND_VOLUME_KEYS, true)

    fun setBackgroundVolumeKeys(context: Context, on: Boolean) =
        prefs(context).edit { putBoolean(KEY_BACKGROUND_VOLUME_KEYS, on) }

    /** Mute the phone's media volume while casting, restore it afterwards. */
    fun mutePhoneWhileCasting(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MUTE_PHONE, true)

    fun setMutePhoneWhileCasting(context: Context, on: Boolean) =
        prefs(context).edit { putBoolean(KEY_MUTE_PHONE, on) }
}
