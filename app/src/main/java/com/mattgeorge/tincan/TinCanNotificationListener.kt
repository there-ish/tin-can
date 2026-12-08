package com.mattgeorge.tincan

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.util.Log
import androidx.core.app.NotificationManagerCompat

/**
 * Tin Can doesn't read notifications. Android only lets an app with an enabled notification
 * listener call MediaSessionManager.getActiveSessions(), which [SourceSessionWatcher] needs to
 * follow the source app's media session (track, art, play state, transport controls).
 */
class TinCanNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        Log.i(TAG, "notification listener connected")
        Handler(Looper.getMainLooper()).post { SourceSessionWatcher.refresh() }
    }

    override fun onListenerDisconnected() {
        Log.i(TAG, "notification listener disconnected")
    }

    companion object {
        private const val TAG = "TinCan.Source"

        fun component(context: Context) = ComponentName(context, TinCanNotificationListener::class.java)

        fun isGranted(context: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }
}
