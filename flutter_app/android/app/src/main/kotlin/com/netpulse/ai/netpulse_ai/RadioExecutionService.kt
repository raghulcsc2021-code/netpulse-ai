package com.netpulse.ai.netpulse_ai

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicBoolean

class RadioExecutionService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        RadioController.ensureNotificationChannel(this)
        val notif = NotificationCompat.Builder(this, RadioController.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("NetPulse AI")
            .setContentText("Checking hardware state & executing radio automation...")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(9001, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(9001, notif)
        }

        val targets = intent?.getStringArrayListExtra("targets") ?: arrayListOf("wifi", "bluetooth")
        val turnOn = intent?.getBooleanExtra("turn_on", false) ?: false
        val virtualOnly = if (intent?.hasExtra("virtual_only") == true) {
            intent.getBooleanExtra("virtual_only", false)
        } else {
            RadioController.getVirtualOnlyPref(this)
        }

        val finished = AtomicBoolean(false)
        val finishService = {
            if (finished.compareAndSet(false, true)) {
                mainHandler.post {
                    try {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf(startId)
                    } catch (_: Exception) {
                    }
                }
            }
        }

        // Safety timeout so foreground service always cleans up even if UI tree stalls.
        mainHandler.postDelayed({ finishService() }, 15000L)

        RadioController.executeTargets(
            context = this,
            targets = targets,
            turnOn = turnOn,
            fromBackground = true,
            allowSettingsFallback = false,
            virtualOnly = virtualOnly,
            onAccessibilityFinished = { finishService() }
        )

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
