package io.github.inoshmatheesha.melodix

import android.app.Application

class MelodixApp : Application() {
    override fun onCreate() {
        super.onCreate()
        MelodixRuntime.init(this)
        // Start unpacking and the backend at once, before the first screen.
        MelodixRuntime.start()
    }
}
