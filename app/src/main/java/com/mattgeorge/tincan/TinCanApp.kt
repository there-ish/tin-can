package com.mattgeorge.tincan

import android.app.Activity
import android.app.Application
import android.os.Bundle

class TinCanApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // A fresh process means no capture is running: undo a mute left behind by a crash.
        PhoneMuter.restoreAfterCrash(this)
        SourceSessionWatcher.init(this)
        registerActivityLifecycleCallbacks(visibility)
    }

    /** Counts started activities, so background-only feedback (VolumeToast) knows when to stay quiet. */
    private val visibility = object : ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) { startedActivities++ }
        override fun onActivityStopped(activity: Activity) { startedActivities-- }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    companion object {
        private var startedActivities = 0

        /** True while any Tin Can activity is visible. Main thread. */
        val inForeground: Boolean get() = startedActivities > 0
    }
}
