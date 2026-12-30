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
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Calendar

object RadioController {
    const val CHANNEL_ID = "netpulse_radio_execution"
    const val PREFS_NAME = "netpulse_native_prefs"
    const val KEY_VIRTUAL_ONLY = "virtual_only"

    fun setVirtualOnlyPref(context: Context, virtualOnly: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_VIRTUAL_ONLY, virtualOnly)
            .apply()
    }

    fun getVirtualOnlyPref(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_VIRTUAL_ONLY, false)
    }

    fun getDeviceStatus(context: Context): Map<String, Any> {
        val wifiOn = isWifiEnabled(context)
        val btOn = isBluetoothEnabled(context)
        val mobileDataOn = isMobileDataEnabled(context)
        val dndOn = isDndEnabled(context)
        val locationOn = isLocationEnabled(context)
        val nfcOn = isNfcEnabled(context)
        val airplaneOn = isAirplaneModeEnabled(context)
        val hotspotState = readHotspotState(context)
        val hotspotOn = hotspotState == true

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val dndGranted = nm?.isNotificationPolicyAccessGranted ?: false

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
            "hotspot" to hotspotOn,
            "hotspot_readable" to (hotspotState != null),
            "battery_level" to batteryLevel,
            "android_sdk" to Build.VERSION.SDK_INT,
            "android_release" to Build.VERSION.RELEASE,
            "accessibility_enabled" to (RadioAccessibilityService.instance != null),
            "exact_alarm_granted" to exactAlarmGranted,
            "dnd_policy_granted" to dndGranted,
            "bluetooth_permission_granted" to btPermGranted,
            "notification_permission_granted" to notifPermGranted,
            "root_available" to isRootAvailable(),
            "shizuku_available" to isShizukuAvailable(),
            "shizuku_granted" to isShizukuGranted(),
            "vpn_guard_active" to NetPulseVpnGuardService.isActive,
            "vpn_permission_granted" to vpnGranted
        )
    }

    fun getTargetHardwareState(context: Context, target: String): Boolean? {
        return when (target) {
            "wifi" -> isWifiEnabled(context)
            "bluetooth" -> isBluetoothEnabled(context)
            "mobile_data" -> isMobileDataEnabled(context)
            "dnd" -> isDndEnabled(context)
            "location" -> isLocationEnabled(context)
            "nfc" -> isNfcEnabled(context)
            "airplane_mode" -> isAirplaneModeEnabled(context)
            "hotspot" -> readHotspotState(context)
            "ringer_mute" -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am != null && am.ringerMode != AudioManager.RINGER_MODE_SILENT
            }
            else -> null
        }
    }

    private fun isWifiEnabled(context: Context): Boolean {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                wm.isWifiEnabled
            } else {
                Settings.Global.getInt(context.contentResolver, Settings.Global.WIFI_ON, 0) != 0
            }
        } catch (_: Throwable) {
            try {
                Settings.Global.getInt(context.contentResolver, Settings.Global.WIFI_ON, 0) != 0
            } catch (_: Throwable) {
                false
            }
        }
    }

    private fun isBluetoothEnabled(context: Context): Boolean {
        return try {
            val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val btAdapter: BluetoothAdapter? = btManager?.adapter
            btAdapter?.isEnabled ?: (Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.BLUETOOTH_ON,
                0
            ) != 0)
        } catch (_: SecurityException) {
            try {
                Settings.Global.getInt(
                    context.contentResolver,
                    Settings.Global.BLUETOOTH_ON,
                    0
                ) != 0
            } catch (_: Throwable) {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isDndEnabled(context: Context): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        return nm != null && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
    }

    private fun isLocationEnabled(context: Context): Boolean {
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lm?.isLocationEnabled ?: false
            } else {
                Settings.Secure.getInt(
                    context.contentResolver,
                    Settings.Secure.LOCATION_MODE,
                    Settings.Secure.LOCATION_MODE_OFF
                ) != Settings.Secure.LOCATION_MODE_OFF
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isNfcEnabled(context: Context): Boolean {
        return try {
            val nfcAdapter = NfcAdapter.getDefaultAdapter(context)
            nfcAdapter?.isEnabled ?: false
        } catch (_: Throwable) {
            false
        }
    }

    private fun isAirplaneModeEnabled(context: Context): Boolean {
        return try {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.AIRPLANE_MODE_ON,
                0
            ) != 0
        } catch (_: Throwable) {
            false
        }
    }

    private fun readHotspotState(context: Context): Boolean? {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return null
            val method = wm.javaClass.getDeclaredMethod("getWifiApState")
            method.isAccessible = true
            val state = method.invoke(wm) as? Int ?: return null
            // WIFI_AP_STATE_ENABLING = 12, WIFI_AP_STATE_ENABLED = 13
            state == 13 || state == 12
        } catch (_: Throwable) {
            try {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    ?: return null
                val method = wm.javaClass.getDeclaredMethod("isWifiApEnabled")
                method.isAccessible = true
                method.invoke(wm) as? Boolean
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun isShizukuAvailable(): Boolean = false

    fun isShizukuGranted(): Boolean = false

    fun requestShizukuPermission() {}

    private fun runShizukuCommand(cmd: String): Boolean = false

    @SuppressLint("MissingPermission")
    private fun isMobileDataEnabled(context: Context): Boolean {
        val cr = context.contentResolver

        // 1. Privileged/direct TelephonyManager check when allowed
        try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && tm != null) {
                return tm.isDataEnabled
            }
        } catch (_: SecurityException) {
            // Expected on Android 10+ for regular apps; fall through to Settings.Global
        } catch (_: Throwable) {
        }

        // 2. Per-default-SIM Settings.Global key (accurate even when Wi-Fi is active & on dual-SIM)
        try {
            val subId = SubscriptionManager.getDefaultDataSubscriptionId()
            if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                val perSub = Settings.Global.getInt(cr, "mobile_data$subId", -1)
                if (perSub == 0 || perSub == 1) {
                    return perSub == 1
                }
            }
        } catch (_: Throwable) {
        }

        // 3. Global mobile_data setting (world-readable on Android 10-17)
        try {
            val globalVal = Settings.Global.getInt(cr, "mobile_data", -1)
            if (globalVal == 0 || globalVal == 1) {
                return globalVal == 1
            }
        } catch (_: Throwable) {
        }

        // 4. Dual-SIM slot keys fallback
        try {
            val sim0 = Settings.Global.getInt(cr, "mobile_data0", -1)
            val sim1 = Settings.Global.getInt(cr, "mobile_data1", -1)
            if (sim0 == 1 || sim1 == 1) return true
            if (sim0 == 0 || sim1 == 0) return false
        } catch (_: Throwable) {
        }

        // 5. Fallback: inspect allNetworks (not only activeNetwork, which hides cellular under Wi-Fi)
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            @Suppress("DEPRECATION")
            val networks = cm.allNetworks
            networks.any { net ->
                val caps = cm.getNetworkCapabilities(net)
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
            }
        } catch (_: Throwable) {
            false
        }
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
        if (runShizukuCommand(cmd)) return "toggled_shizuku"
        if (isRootAvailable() && runSuCommand(cmd)) return "toggled_root"
        return null
    }

    fun stopVpnGuard(context: Context) {
        if (!NetPulseVpnGuardService.isActive) return
        try {
            context.startService(
                Intent(context, NetPulseVpnGuardService::class.java).apply {
                    action = NetPulseVpnGuardService.ACTION_STOP
                }
            )
        } catch (_: Exception) {
        }
    }

    fun startVpnGuard(context: Context): Boolean {
        return try {
            context.startService(
                Intent(context, NetPulseVpnGuardService::class.java).apply {
                    action = NetPulseVpnGuardService.ACTION_START
                }
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun executeTargets(
        context: Context,
        targets: List<String>,
        turnOn: Boolean,
        fromBackground: Boolean = false,
        allowSettingsFallback: Boolean = true,
        virtualOnly: Boolean = false,
        onAccessibilityFinished: ((Map<String, String>) -> Unit)? = null
    ): Map<String, String> {
        val results = mutableMapOf<String, String>()
        val accessibilityTargets = mutableListOf<String>()
        val hasAccessibility = RadioAccessibilityService.instance != null
        val vpnGranted = try {
            VpnService.prepare(context) == null
        } catch (_: Throwable) {
            false
        }

        // Turning Wi-Fi or Mobile Data back ON should always release VPN Guard.
        if (turnOn && (targets.contains("wifi") || targets.contains("mobile_data")) && NetPulseVpnGuardService.isActive) {
            stopVpnGuard(context)
        }

        for (target in targets.distinct()) {
            // Check REAL hardware state first: only touch hardware that actually needs to change!
            val currentOn = getTargetHardwareState(context, target)
            if (currentOn != null && currentOn == turnOn) {
                results[target] = if (turnOn) "already_on" else "already_off"
                continue
            }

            when (target) {
                "dnd" -> {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    if (nm != null && nm.isNotificationPolicyAccessGranted) {
                        nm.setInterruptionFilter(
                            if (turnOn) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                            else NotificationManager.INTERRUPTION_FILTER_ALL
                        )
                        results[target] = "toggled_native"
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
                        if (adapter != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                            @Suppress("DEPRECATION")
                            val ok = if (turnOn) adapter.enable() else adapter.disable()
                            if (ok) status = "toggled_native"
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
                        if (wm != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                            @Suppress("DEPRECATION")
                            if (wm.setWifiEnabled(turnOn)) status = "toggled_native"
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
                            startVpnGuard(context)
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
                            startVpnGuard(context)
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
                        results[target] = "toggled_native"
                    } catch (_: SecurityException) {
                        results[target] = "needs_dnd_permission"
                    }
                }
            }
        }

        if (!virtualOnly && accessibilityTargets.isNotEmpty()) {
            RadioAccessibilityService.instance?.enqueueToggles(
                targets = accessibilityTargets,
                turnOn = turnOn,
                onComplete = { autoResults ->
                    val merged = results.toMutableMap()
                    merged.putAll(autoResults)
                    if (!turnOn && (targets.contains("wifi") || targets.contains("mobile_data"))) {
                        val wifiStillOn = isWifiEnabled(context)
                        val dataStillOn = isMobileDataEnabled(context)
                        if (!wifiStillOn && !dataStillOn && NetPulseVpnGuardService.isActive) {
                            stopVpnGuard(context)
                        }
                    }
                    if (fromBackground) {
                        postVerificationNotification(context, targets, turnOn)
                    }
                    onAccessibilityFinished?.invoke(merged)
                }
            )
        } else {
            if (!turnOn && !virtualOnly && (targets.contains("wifi") || targets.contains("mobile_data"))) {
                if (!isWifiEnabled(context) && !isMobileDataEnabled(context) && NetPulseVpnGuardService.isActive) {
                    stopVpnGuard(context)
                }
            }
            if (fromBackground) {
                val pendingManual = results.filterValues {
                    it == "needs_accessibility" || it == "needs_dnd_permission" || it == "needs_vpn_permission"
                }.keys
                if (pendingManual.isNotEmpty()) {
                    postActionNotification(context, pendingManual.toList(), turnOn)
                } else {
                    postVerificationNotification(context, targets, turnOn)
                }
            }
            onAccessibilityFinished?.invoke(results)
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
        val vpnCutTargets = mutableListOf<String>()
        val hotspotReadable = status["hotspot_readable"] == true
        val vpnActive = NetPulseVpnGuardService.isActive

        for (t in targets) {
            val actual = status[t] as? Boolean ?: false
            targetStates[t] = actual
            if (t == "hotspot" && !hotspotReadable) {
                continue
            }
            val maskedByVpn = !expectedOn && (t == "wifi" || t == "mobile_data") && vpnActive && actual
            if (maskedByVpn) {
                vpnCutTargets.add(t)
            }
            if (actual != expectedOn) {
                mismatches.add(t)
            }
        }

        return mapOf(
            "verified" to mismatches.isEmpty(),
            "mismatches" to mismatches,
            "states" to targetStates,
            "vpn_guard_active" to vpnActive,
            "vpn_cut_targets" to vpnCutTargets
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

    private fun postVerificationNotification(context: Context, targets: List<String>, turnOn: Boolean) {
        val verification = verifyTargetsState(context, targets, turnOn)
        val mismatches = (verification["mismatches"] as? List<*>)?.map { it.toString() } ?: emptyList()
        val vpnCut = (verification["vpn_cut_targets"] as? List<*>)?.map { it.toString() } ?: emptyList()
        ensureNotificationChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val actionWord = if (turnOn) "enabled" else "turned off"
        val title = when {
            mismatches.isEmpty() -> "NetPulse AI Timer Verified"
            vpnCut.size == mismatches.size && vpnCut.isNotEmpty() -> "NetPulse AI VPN Cut Active"
            else -> "NetPulse AI Timer Partially Verified"
        }
        val text = when {
            mismatches.isEmpty() -> "Hardware $actionWord: ${targets.joinToString(", ") { it.replace("_", " ").uppercase() }}"
            vpnCut.size == mismatches.size && vpnCut.isNotEmpty() -> "Traffic blocked via VPN Guard: ${vpnCut.joinToString(", ") { it.replace("_", " ").uppercase() }}"
            else -> "Still ${if (turnOn) "OFF" else "ON"}: ${mismatches.joinToString(", ") { it.replace("_", " ").uppercase() }}"
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(text)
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
            .setContentText("$summary (Enable NetPulse Accessibility for auto mode)")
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
        repeatDaily: Boolean,
        virtualOnly: Boolean = getVirtualOnlyPref(context)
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
            putExtra("virtual_only", virtualOnly)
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
