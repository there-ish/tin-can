package com.mattgeorge.tincan

import android.content.Context
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.MediaIntentReceiver
import com.google.android.gms.cast.framework.media.NotificationOptions

/** Referenced from AndroidManifest.xml (OPTIONS_PROVIDER_CLASS_NAME). */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        // The framework's media notification + remote-playback MediaSession. The MediaSession is
        // what lets the hardware volume keys drive the Cast device's volume.
        // Play/pause and previous/next reach Tin Can's receiver, which forwards them to the source
        // app through the phone (ReceiverLink). The compact view keeps play/pause + stop.
        val notification = NotificationOptions.Builder()
            .setActions(
                listOf(
                    MediaIntentReceiver.ACTION_SKIP_PREV,
                    MediaIntentReceiver.ACTION_TOGGLE_PLAYBACK,
                    MediaIntentReceiver.ACTION_SKIP_NEXT,
                    MediaIntentReceiver.ACTION_STOP_CASTING,
                ),
                intArrayOf(1, 3),
            )
            .setTargetActivityClassName(MainActivity::class.java.name)
            .build()
        val media = CastMediaOptions.Builder()
            .setMediaSessionEnabled(true)
            .setNotificationOptions(notification)
            .setMediaIntentReceiverClassName(MediaIntentReceiver::class.java.name)
            .build()
        return CastOptions.Builder()
            .setReceiverApplicationId(BuildConfig.CAST_RECEIVER_APP_ID)
            .setCastMediaOptions(media)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}
