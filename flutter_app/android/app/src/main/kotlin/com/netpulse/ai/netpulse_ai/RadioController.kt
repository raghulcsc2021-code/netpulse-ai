package com.netpulse.ai.netpulse_ai

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Calendar

object RadioController {
    const val CHANNEL_ID = "netpulse_radio_execution"
    const val PREFS_NAME = "netpulse_native_prefs"

    fun getDeviceStatus(context: Context): Map<String, Any> {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val wifiOn = wifiManager?.isWifiEnabled ?: false

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val btAdapter: BluetoothAdapter? = btManager?.adapter
        val btOn = try {
            btAdapter?.isEnabled ?: false
        } catch (_: SecurityException) {
            false
        }

        val mobileDataOn = isMobileDataEnabled(context)

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val dndOn = nm != null && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        val dndGranted = nm?.isNotificationPolicyAccessGranted ?: false

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val locationOn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lm?.isLocationEnabled ?: false
        } else {
            true
        }

        val nfcAdapter = NfcAdapter.getDefaultAdapter(context)
        val nfcOn = nfcAdapter?.isEnabled ?: false

        val airplaneOn = Settings.Global.getInt(
            context.contentResolver,
            Settings.Global.AIRPLANE_MODE_ON,
            0
        ) != 0

        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val batteryLevel = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 80

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val exactAlarmGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager?.canScheduleExactAlarms() ?: false
        } else {
            true
        }

        val btPermGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val notifPermGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val shizukuAvailable = isShizukuAvailable()
        val shizukuGranted = isShizukuGranted()

        val vpnGranted = try {
            VpnService.prepare(context) == null
        } catch (_: Throwable) {
            false
        }

        return mapOf(
            "wifi" to wifiOn,
            "bluetooth" to btOn,
            "mobile_data" to mobileDataOn,
            "dnd" to dndOn,
            "location" to locationOn,
            "nfc" to nfcOn,
            "airplane_mode" to airplaneOn,
            "hotspot" to false,
            "battery_level" to batteryLevel,
            "android_sdk" to Build.VERSION.SDK_INT,
            "android_release" to Build.VERSION.RELEASE,
            "accessibility_enabled" to (RadioAccessibilityService.instance != null),
            "exact_alarm_granted" to exactAlarmGranted,
            "dnd_policy_granted" to dndGranted,
            "bluetooth_permission_granted" to btPermGranted,
            "notification_permission_granted" to notifPermGranted,
            "root_available" to isRootAvailable(),
            "shizuku_available" to shizukuAvailable,
            "shizuku_granted" to shizukuGranted,
            "vpn_guard_active" to NetPulseVpnGuardService.isActive,
            "vpn_permission_granted" to vpnGranted
        )
    }

    fun isShizukuAvailable(): Boolean = false

    fun isShizukuGranted(): Boolean = false

    fun requestShizukuPermission() {}

    private fun runShizukuCommand(cmd: String): Boolean = false

    @SuppressLint("MissingPermission")
    private fun isMobileDataEnabled(context: Context): Boolean {
        try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && tm != null) {
                return tm.isDataEnabled
            }
        } catch (_: Exception) {
        }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val net = cm?.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
    }

    private fun isRootAvailable(): Boolean {
        val paths = arrayOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su")
        return paths.any { java.io.File(it).exists() }
    }

    private fun runSuCommand(cmd: String): Boolean {
        return try {
            val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            proc.waitFor() == 0
        } catch (_: Exception) {
            false
        }
    }

    private fun runPrivilegedCommand(cmd: String): String? {
        if (runShizukuCommand(cmd)) return "toggled_virtual_shizuku"
        if (isRootAvailable() && runSuCommand(cmd)) return "toggled_virtual_root"
        return null
    }

    @SuppressLint("MissingPermission")
    fun executeTargets(
        context: Context,
        targets: List<String>,
        turnOn: Boolean,
        fromBackground: Boolean = false,
        allowSettingsFallback: Boolean = true,
        virtualOnly: Boolean = true
    ): Map<String, String> {
        val results = mutableMapOf<String, String>()
        val accessibilityTargets = mutableListOf<String>()
        val hasAccessibility = RadioAccessibilityService.instance != null
        val vpnGranted = try {
            VpnService.prepare(context) == null
        } catch (_: Throwable) {
            false
        }

        if (turnOn && (targets.contains("wifi") || targets.contains("mobile_data")) && NetPulseVpnGuardService.isActive) {
            try {
                context.startService(
                    Intent(context, NetPulseVpnGuardService::class.java).apply {
                        action = NetPulseVpnGuardService.ACTION_STOP
                    }
                )
            } catch (_: Exception) {
            }
        }

        for (target in targets) {
            when (target) {
                "dnd" -> {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    if (nm != null && nm.isNotificationPolicyAccessGranted) {
                        nm.setInterruptionFilter(
                            if (turnOn) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                            else NotificationManager.INTERRUPTION_FILTER_ALL
                        )
                        results[target] = "toggled_virtual_native"
                    } else {
                        results[target] = "needs_dnd_permission"
                        if (!virtualOnly && !fromBackground && allowSettingsFallback && targets.size == 1) {
                            openIntentSafe(context, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                        }
                    }
                }
                "bluetooth" -> {
                    var status: String? = null
                    try {
                        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                        val adapter = bm?.adapter
                        if (adapter != null) {
                            @Suppress("DEPRECATION")
                            val ok = if (turnOn) adapter.enable() else adapter.disable()
                            if (ok) status = "toggled_virtual_native"
                        }
                    } catch (_: Exception) {
                    }
                    if (status == null) {
                        status = runPrivilegedCommand("svc bluetooth ${if (turnOn) "enable" else "disable"}")
                    }
                    if (status != null) {
                        results[target] = status
                    } else if (!virtualOnly && hasAccessibility) {
                        accessibilityTargets.add(target)
                        results[target] = "queued_accessibility"
                    } else if (virtualOnly) {
                        results[target] = "os_restricted_android13_plus"
                    } else {
                        results[target] = "needs_accessibility"
                        if (!fromBackground && allowSettingsFallback && targets.size == 1) {
                            openIntentSafe(context, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                        }
                    }
                }
                "wifi" -> {
                    var status: String? = null
                    try {
                        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                        if (wm != null) {
                            @Suppress("DEPRECATION")
                            if (wm.setWifiEnabled(turnOn)) status = "toggled_virtual_native"
                        }
                    } catch (_: Exception) {
                    }
                    if (status == null) {
                        status = runPrivilegedCommand("svc wifi ${if (turnOn) "enable" else "disable"}")
                    }
                    if (status != null) {
                        results[target] = status
                    } else if (!turnOn && virtualOnly) {
                        if (vpnGranted) {
                            context.startService(
                                Intent(context, NetPulseVpnGuardService::class.java).apply {
                                    action = NetPulseVpnGuardService.ACTION_START
                                }
                            )
                            results[target] = "toggled_virtual_vpn"
                        } else {
                            results[target] = "needs_vpn_permission"
                        }
                    } else if (turnOn && virtualOnly) {
                        results[target] = "toggled_virtual_vpn"
                    } else if (!virtualOnly && hasAccessibility) {
                        accessibilityTargets.add(target)
                        results[target] = "queued_accessibility"
                    } else {
                        results[target] = "needs_accessibility"
                        if (!fromBackground && allowSettingsFallback && targets.size == 1) {
                            val panelIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                Intent(Settings.Panel.ACTION_WIFI)
                            } else {
                                Intent(Settings.ACTION_WIFI_SETTINGS)
                            }
                            openIntentSafe(context, panelIntent)
                        }
                    }
                }
                "mobile_data" -> {
                    val status = runPrivilegedCommand("svc data ${if (turnOn) "enable" else "disable"}")
                    if (status != null) {
                        results[target] = status
                    } else if (!turnOn && virtualOnly) {
                        if (vpnGranted) {
                            context.startService(
                                Intent(context, NetPulseVpnGuardService::class.java).apply {
                                    action = NetPulseVpnGuardService.ACTION_START
                                }
                            )
                            results[target] = "toggled_virtual_vpn"
                        } else {
                            results[target] = "needs_vpn_permission"
                        }
                    } else if (turnOn && virtualOnly) {
                        results[target] = "toggled_virtual_vpn"
                    } else if (!virtualOnly && hasAccessibility) {
                        accessibilityTargets.add(target)
                        results[target] = "queued_accessibility"
                    } else {
                        results[target] = "needs_accessibility"
                        if (!fromBackground && allowSettingsFallback && targets.size == 1) {
                            val panelIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                            } else {
                                Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
                            }
                            openIntentSafe(context, panelIntent)
                        }
                    }
                }
                "location" -> {
                    val status = runPrivilegedCommand("settings put secure location_mode ${if (turnOn) 3 else 0}")
                    if (status != null) {
                        results[target] = status
                    } else if (!virtualOnly && hasAccessibility) {
                        accessibilityTargets.add(target)
                        results[target] = "queued_accessibility"
                    } else if (virtualOnly) {
                        results[target] = "os_restricted"
                    } else {
                        results[target] = "needs_accessibility"
                        if (!fromBackground && allowSettingsFallback && targets.size == 1) {
                            openIntentSafe(context, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                        }
                    }
                }
                "nfc" -> {
                    val status = runPrivilegedCommand("svc nfc ${if (turnOn) "enable" else "disable"}")
                    if (status != null) {
                        results[target] = status
                    } else if (!virtualOnly && hasAccessibility) {
                        accessibilityTargets.add(target)
                        results[target] = "queued_accessibility"
                    } else if (virtualOnly) {
                        results[target] = "os_restricted"
                    } else {
                        results[target] = "needs_accessibility"
                        if (!fromBackground && allowSettingsFallback && targets.size == 1) {
                            openIntentSafe(context, Intent(Settings.ACTION_NFC_SETTINGS))
                        }
                    }
                }
                "airplane_mode" -> {
                    val status = runPrivilegedCommand("cmd connectivity airplane-mode ${if (turnOn) "enable" else "disable"}")
                    if (status != null) {
                        results[target] = status
                    } else if (!virtualOnly && hasAccessibility) {
                        accessibilityTargets.add(target)
                        results[target] = "queued_accessibility"
                    } else if (virtualOnly) {
                        results[target] = "os_restricted"
                    } else {
                        results[target] = "needs_accessibility"
                        if (!fromBackground && allowSettingsFallback && targets.size == 1) {
                            openIntentSafe(context, Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS))
                        }
                    }
                }
                "hotspot" -> {
                    if (!virtualOnly && hasAccessibility) {
                        accessibilityTargets.add(target)
                        results[target] = "queued_accessibility"
                    } else if (virtualOnly) {
                        results[target] = "os_restricted"
                    } else {
                        results[target] = "needs_accessibility"
                        if (!fromBackground && allowSettingsFallback && targets.size == 1) {
                            openIntentSafe(context, Intent(Settings.ACTION_WIRELESS_SETTINGS))
                        }
                    }
                }
                "ringer_mute" -> {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    try {
                        am?.ringerMode = if (turnOn) AudioManager.RINGER_MODE_NORMAL else AudioManager.RINGER_MODE_SILENT
                        results[target] = "toggled_virtual_native"
                    } catch (_: SecurityException) {
                        results[target] = "needs_dnd_permission"
                    }
                }
            }
        }

        if (!virtualOnly && accessibilityTargets.isNotEmpty()) {
            RadioAccessibilityService.instance?.enqueueToggles(accessibilityTargets, turnOn)
        }

        if (fromBackground) {
            val pendingManual = results.filterValues {
                it == "needs_accessibility" || it == "needs_dnd_permission" || it == "needs_vpn_permission"
            }.keys
            if (pendingManual.isNotEmpty()) {
                postActionNotification(context, pendingManual.toList(), turnOn)
            } else {
                postCompletedNotification(context, targets, turnOn)
            }
        }

        return results
    }

    fun verifyTargetsState(
        context: Context,
        targets: List<String>,
        expectedOn: Boolean
    ): Map<String, Any> {
        val status = getDeviceStatus(context)
        val mismatches = mutableListOf<String>()
        val targetStates = mutableMapOf<String, Boolean>()
        val vpnActive = NetPulseVpnGuardService.isActive

        for (t in targets) {
            val actual = status[t] as? Boolean ?: false
            val virtuallyCut = !expectedOn && (t == "wifi" || t == "mobile_data") && vpnActive
            targetStates[t] = if (virtuallyCut) false else actual
            if (t != "hotspot" && actual != expectedOn && !virtuallyCut) {
                mismatches.add(t)
            }
        }

        return mapOf(
            "verified" to mismatches.isEmpty(),
            "mismatches" to mismatches,
            "states" to targetStates,
            "vpn_guard_active" to vpnActive
        )
    }

    private fun openIntentSafe(context: Context, intent: Intent) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    fun ensureNotificationChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "NetPulse AI Radio Timers",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Notifications for scheduled 12h AM/PM radio shutoffs"
        }
        nm.createNotificationChannel(channel)
    }

    private fun postCompletedNotification(context: Context, targets: List<String>, turnOn: Boolean) {
        ensureNotificationChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val actionWord = if (turnOn) "enabled" else "turned off"
        val summary = targets.joinToString(", ") { it.replace("_", " ").uppercase() }
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("NetPulse AI Timer Verified")
            .setContentText("Virtually $actionWord: $summary")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        nm.notify(System.currentTimeMillis().toInt(), notif)
    }

    private fun postActionNotification(context: Context, targets: List<String>, turnOn: Boolean) {
        ensureNotificationChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val panelIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
        } else {
            Intent(Settings.ACTION_WIRELESS_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pi = PendingIntent.getActivity(
            context,
            2025,
            panelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val summary = targets.joinToString(", ") { it.replace("_", " ").uppercase() }
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("NetPulse Timer: Tap to ${if (turnOn) "Enable" else "Turn Off"}")
            .setContentText("$summary (Enable Shizuku or Accessibility for auto mode)")
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        nm.notify(2025, notif)
    }

    fun scheduleExact12hAlarm(
        context: Context,
        scheduleId: String,
        hour12: Int,
        minute: Int,
        period: String,
        targets: List<String>,
        turnOn: Boolean,
        repeatDaily: Boolean
    ): Long {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val hour24 = when {
            period.equals("AM", ignoreCase = true) && hour12 == 12 -> 0
            period.equals("PM", ignoreCase = true) && hour12 != 12 -> hour12 + 12
            else -> hour12
        }

        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour24)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }

        val intent = Intent(context, RadioAlarmReceiver::class.java).apply {
            action = "com.netpulse.ai.ACTION_EXECUTE_RADIO_SCHEDULE"
            putExtra("schedule_id", scheduleId)
            putStringArrayListExtra("targets", ArrayList(targets))
            putExtra("turn_on", turnOn)
            putExtra("repeat_daily", repeatDaily)
            putExtra("hour_12", hour12)
            putExtra("minute", minute)
            putExtra("period", period)
        }

        val requestCode = scheduleId.hashCode()
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }

        if (canExact) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
        }
        return cal.timeInMillis
    }

    fun cancelAlarm(context: Context, scheduleId: String) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, RadioAlarmReceiver::class.java).apply {
            action = "com.netpulse.ai.ACTION_EXECUTE_RADIO_SCHEDULE"
        }
        val pi = PendingIntent.getBroadcast(
            context,
            scheduleId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pi)
    }
}
