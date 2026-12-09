package com.abodenestly.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.abodenestly.sync.SyncEngine
import com.abodenestly.sync.SyncEngineProvider

class AbodeNestlyApp : Application(), SyncEngineProvider {
    lateinit var graph: AppGraph
        private set

    /** The background worker runs the same engine the screens kick. */
    override val syncEngine: SyncEngine get() = graph.sync

    override suspend fun prepareBackgroundSync() {
        if (graph.database.current.value != null) return
        val id = graph.lastHousehold.read() ?: return
        graph.database.open(id)
    }

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        // PANT-16: the channel the push notifications use; Android 8+ needs one, and it is harmless to create it again.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel("notices", "Notices", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
}
