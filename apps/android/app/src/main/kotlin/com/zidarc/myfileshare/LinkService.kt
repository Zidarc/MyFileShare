package com.zidarc.myfileshare

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.zidarc.myfileshare.core.Snapshot

/** Does nothing itself: while it runs, Android keeps the app alive so the laptop can reach it. It runs while a laptop is paired. */
class LinkService : Service() {
    override fun onBind(intent: Intent) = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        try {
            ServiceCompat.startForeground(this, Notices.CONNECTION, app.notices.connection(app.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            running = true
        } catch (e: IllegalStateException) { // Android restarted us at a moment it doesn't allow this. The next alarm tries again.
            Diary.note("not allowed to run right now: ${e.javaClass.simpleName}")
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
    }

    companion object {
        @Volatile private var running = false

        /** Starts, updates or stops it, whatever fits. */
        fun show(app: App, snapshot: Snapshot) {
            val service = Intent(app, LinkService::class.java)
            when {
                snapshot.computers.isEmpty() -> if (running) app.stopService(service)
                running -> app.notices.update(snapshot)
                else -> try {
                    ContextCompat.startForegroundService(app, service)
                } catch (e: IllegalStateException) { // only without the "unrestricted battery" step of the setup
                    Diary.note("not allowed to start right now: ${e.javaClass.simpleName}")
                }
            }
        }
    }
}

/** After the phone starts, after an update, and every few minutes to check the connection. */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Anything that gets here has already started the app, and with it the engine.
        val app = context.app
        app.state.value?.let { LinkService.show(app, it) }
        if (intent.action == null) app.presence.checkIn() else Diary.note("woken by ${intent.action}")
    }
}
