package com.laplacereader.android

import android.app.Application
import com.laplacereader.android.app.AppContainer

/**
 * Application entry point owning the process-wide [AppContainer] dependency graph.
 */
class LaPlaceApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(applicationContext)
    }

    override fun onTerminate() {
        super.onTerminate()
        if (::container.isInitialized) {
            container.release()
        }
    }
}
