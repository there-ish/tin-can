package com.mattgeorge.tincan

import android.content.Context
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions

/** Referenced from AndroidManifest.xml (OPTIONS_PROVIDER_CLASS_NAME). */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        // No Cast SDK media session and no Cast SDK media notification: the lock screen should show
        // only the source app's player. Volume keys are handled by Tin Can's own remote session
        // (BackgroundVolumeKeys); Tin Can's foreground notification has Volume −/+ and Stop.
        val media = CastMediaOptions.Builder()
            .setMediaSessionEnabled(false)
            .setNotificationOptions(null)
            .build()
        return CastOptions.Builder()
            .setReceiverApplicationId(BuildConfig.CAST_RECEIVER_APP_ID)
            .setCastMediaOptions(media)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}
