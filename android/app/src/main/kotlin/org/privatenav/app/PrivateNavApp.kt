package org.privatenav.app

import android.app.Application
import androidx.work.Configuration
import org.privatenav.app.packs.PackWorker

class PrivateNavApp : Application(), Configuration.Provider {
    val graph: AppGraph by lazy { AppGraph(this) }

    /** WorkManager starts on first use (its startup initializer is removed in the manifest) with the pack worker factory. */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(PackWorker.Factory { graph.packManager }).build()
}
