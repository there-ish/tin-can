package com.mattgeorge.tincan

import android.app.Application

class TinCanApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // A fresh process means no capture is running: undo a mute left behind by a crash.
        PhoneMuter.restoreAfterCrash(this)
        SourceSessionWatcher.init(this)
    }
}
