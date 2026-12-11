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

    // ---- chosen app, recent apps, chosen Cast device, first-run setup ----

    private const val KEY_APP = "selected_package"
    private const val KEY_RECENT = "recent_packages"
    private const val KEY_DEVICE_ID = "cast_device_route_id"
    private const val KEY_DEVICE_NAME = "cast_device_name"
    private const val KEY_SETUP_DONE = "setup_done"
    const val MAX_RECENT = 5

    /** The app to capture. Before stage 6 this lived in MainActivity's own preferences file. */
    fun selectedApp(context: Context): String? =
        prefs(context).getString(KEY_APP, null)
            ?: context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).getString(KEY_APP, null)

    /** Choose [packageName] and put it at the front of the recent list. */
    fun setSelectedApp(context: Context, packageName: String) {
        val recent = listOf(packageName) + recentApps(context).filter { it != packageName }
        prefs(context).edit {
            putString(KEY_APP, packageName)
            putString(KEY_RECENT, recent.take(MAX_RECENT).joinToString("\n"))
        }
    }

    /** Apps chosen in Tin Can, most recent first. */
    fun recentApps(context: Context): List<String> =
        prefs(context).getString(KEY_RECENT, null)?.split("\n")?.filter { it.isNotBlank() }
            ?: listOfNotNull(selectedApp(context))

    /** The Cast device to cast to: its MediaRouter route id and name (name is the fallback match). */
    data class CastDevice(val routeId: String, val name: String)

    fun castDevice(context: Context): CastDevice? {
        val p = prefs(context)
        val id = p.getString(KEY_DEVICE_ID, null) ?: return null
        return CastDevice(id, p.getString(KEY_DEVICE_NAME, null) ?: "?")
    }

    fun setCastDevice(context: Context, device: CastDevice) = prefs(context).edit {
        putString(KEY_DEVICE_ID, device.routeId)
        putString(KEY_DEVICE_NAME, device.name)
    }

    /** First-run setup was finished or skipped through; after that the main screen opens directly. */
    fun setupDone(context: Context): Boolean = prefs(context).getBoolean(KEY_SETUP_DONE, false)

    fun setSetupDone(context: Context) = prefs(context).edit { putBoolean(KEY_SETUP_DONE, true) }
}
