package com.droiddesktop.launcher

import android.app.Application
import android.content.Context
import com.droiddesktop.launcher.core.AppContainer
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * DroidDesktop process entry point. Initializes LSPosed HiddenApiBypass early for
 * privileged reflection paths and routes Android trim-memory callbacks to [AppContainer].
 */
class DroidDesktopApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        runCatching {
            HiddenApiBypass.addHiddenApiExemptions("")
        }
    }

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::container.isInitialized) {
            container.onTrimMemory(level)
        }
    }
}
