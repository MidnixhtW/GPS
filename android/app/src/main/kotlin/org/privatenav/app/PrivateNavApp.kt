package org.privatenav.app

import android.app.Application

class PrivateNavApp : Application() {
    val graph: AppGraph by lazy { AppGraph(this) }
}
