package com.xlab.camera.save

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.xlab.camera.App
import com.xlab.camera.Diagnostics
import com.xlab.camera.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Keeps the app alive while photos are being finished, even after it is closed. */
class SaveService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var watching: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Saving photos", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_saving).setContentTitle("Saving photos").build()
        ServiceCompat.startForeground(this, 1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        watching?.cancel()
        watching = scope.launch {
            (application as App).pending.first { it == 0 }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        Diagnostics.log("Saving took longer than Android allows in the background")
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "saving"

        fun start(context: Context) {
            // saving still works without it while the app is open
            runCatching { ContextCompat.startForegroundService(context, Intent(context, SaveService::class.java)) }
                .onFailure { Diagnostics.log("Could not start the saving service", it) }
        }
    }
}
