package com.mattgeorge.tincan

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** The permissions and special access Tin Can asks for, and the system screens that grant them. */
object Permissions {

    fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Tin Can may post its notification (runtime permission on Android 13+, and not blocked). */
    fun notificationsOn(context: Context): Boolean {
        val permission = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            granted(context, Manifest.permission.POST_NOTIFICATIONS)
        return permission && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /** Notification access, so [SourceSessionWatcher] can see other apps' media sessions. */
    fun notificationAccessOn(context: Context): Boolean = TinCanNotificationListener.isGranted(context)

    /** Android 17+ gates LAN access (incl. mDNS Cast discovery) behind a runtime permission. */
    val localNetworkNeeded: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN

    fun localNetworkOn(context: Context): Boolean =
        !localNetworkNeeded || granted(context, Manifest.permission.ACCESS_LOCAL_NETWORK)

    /** Playback capture needs RECORD_AUDIO (it only records the chosen app, not the microphone). */
    fun recordAudioOn(context: Context): Boolean = granted(context, Manifest.permission.RECORD_AUDIO)

    fun openAppInfo(activity: Activity) {
        activity.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)),
        )
    }

    fun openNotificationSettings(activity: Activity) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
        try {
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            openAppInfo(activity)
        }
    }

    /** Straight to Tin Can's switch where the system supports it, else the list of apps. */
    fun openNotificationAccess(activity: Activity) {
        val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            activity.startActivity(list)
            return
        }
        val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
            TinCanNotificationListener.component(activity).flattenToString(),
        )
        try {
            activity.startActivity(detail)
        } catch (_: ActivityNotFoundException) {
            activity.startActivity(list)
        }
    }
}
