package com.netpulse.ai.netpulse_ai

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class RadioExecutionService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        RadioController.ensureNotificationChannel(this)
        val notif = NotificationCompat.Builder(this, RadioController.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("NetPulse AI")
            .setContentText("Executing scheduled radio shutoff...")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(9001, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(9001, notif)
        }

        val targets = intent?.getStringArrayListExtra("targets") ?: arrayListOf("wifi", "bluetooth")
        val turnOn = intent?.getBooleanExtra("turn_on", false) ?: false

        RadioController.executeTargets(this, targets, turnOn, fromBackground = true)

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
    }
}
