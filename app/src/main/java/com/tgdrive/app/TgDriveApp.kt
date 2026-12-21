package com.tgdrive.app

import android.app.Application
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.tgdrive.app.work.Notifications
import com.tgdrive.app.work.Scheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

class TgDriveApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(this))
        }
        Notifications.ensureChannel(this)
        graph = AppGraph(this)
        // A transfer that was running when the process died goes back to the queue.
        // Must finish before any worker can start, or it could flip a live transfer back to QUEUED.
        runBlocking(Dispatchers.IO) { graph.db.transfers().resetRunning() }
        Scheduler.scheduleAutoSync(this, graph.prefs)
    }
}

val android.content.Context.graph: AppGraph
    get() = (applicationContext as TgDriveApp).graph
