package com.netpulse.ai.netpulse_ai

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class RadioAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            return
        }

        val targets = intent.getStringArrayListExtra("targets") ?: arrayListOf("wifi", "bluetooth")
        val turnOn = intent.getBooleanExtra("turn_on", false)
        val repeatDaily = intent.getBooleanExtra("repeat_daily", false)
        val scheduleId = intent.getStringExtra("schedule_id") ?: "default"
        val hour12 = intent.getIntExtra("hour_12", 11)
        val minute = intent.getIntExtra("minute", 0)
        val period = intent.getStringExtra("period") ?: "PM"
        val virtualOnly = if (intent.hasExtra("virtual_only")) {
            intent.getBooleanExtra("virtual_only", false)
        } else {
            RadioController.getVirtualOnlyPref(context)
        }

        val serviceIntent = Intent(context, RadioExecutionService::class.java).apply {
            putStringArrayListExtra("targets", targets)
            putExtra("turn_on", turnOn)
            putExtra("virtual_only", virtualOnly)
        }
        ContextCompat.startForegroundService(context, serviceIntent)

        if (repeatDaily) {
            RadioController.scheduleExact12hAlarm(
                context = context,
                scheduleId = scheduleId,
                hour12 = hour12,
                minute = minute,
                period = period,
                targets = targets,
                turnOn = turnOn,
                repeatDaily = true,
                virtualOnly = virtualOnly
            )
        }
    }
}
