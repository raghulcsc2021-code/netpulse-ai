package com.netpulse.ai.netpulse_ai

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private val CHANNEL = "com.netpulse.ai/radio"

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL).setMethodCallHandler { call, result ->
            when (call.method) {
                "getDeviceStatus" -> {
                    result.success(RadioController.getDeviceStatus(this))
                }
                "executeTargets" -> {
                    val targets = call.argument<List<String>>("targets") ?: emptyList()
                    val turnOn = call.argument<Boolean>("turnOn") ?: false
                    val allowSettingsFallback = call.argument<Boolean>("allowSettingsFallback") ?: true
                    val virtualOnly = call.argument<Boolean>("virtualOnly") ?: true
                    val res = RadioController.executeTargets(
                        this,
                        targets,
                        turnOn,
                        fromBackground = false,
                        allowSettingsFallback = allowSettingsFallback,
                        virtualOnly = virtualOnly
                    )
                    result.success(res)
                }
                "scheduleExact12hAlarm" -> {
                    val id = call.argument<String>("id") ?: "default"
                    val hour12 = call.argument<Int>("hour12") ?: 11
                    val minute = call.argument<Int>("minute") ?: 0
                    val period = call.argument<String>("period") ?: "PM"
                    val targets = call.argument<List<String>>("targets") ?: listOf("wifi", "bluetooth")
                    val turnOn = call.argument<Boolean>("turnOn") ?: false
                    val repeatDaily = call.argument<Boolean>("repeatDaily") ?: true

                    val triggerAt = RadioController.scheduleExact12hAlarm(
                        this, id, hour12, minute, period, targets, turnOn, repeatDaily
                    )
                    result.success(triggerAt)
                }
                "cancelAlarm" -> {
                    val id = call.argument<String>("id") ?: "default"
                    RadioController.cancelAlarm(this, id)
                    result.success(true)
                }
                "requestRuntimePermissions" -> {
                    val perms = mutableListOf<String>()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        perms.add(Manifest.permission.BLUETOOTH_CONNECT)
                        perms.add(Manifest.permission.BLUETOOTH_SCAN)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        perms.add(Manifest.permission.POST_NOTIFICATIONS)
                        perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
                    }
                    perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
                    ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1001)
                    result.success(true)
                }
                "openAccessibilitySettings" -> {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    result.success(true)
                }
                "openExactAlarmSettings" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                            data = Uri.parse("package:$packageName")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                    }
                    result.success(true)
                }
                "openDndSettings" -> {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    result.success(true)
                }
                "openInternetPanel" -> {
                    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                    } else {
                        Intent(Settings.ACTION_WIRELESS_SETTINGS)
                    }
                    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    result.success(true)
                }
                "setGeminiConfig" -> {
                    val apiKey = call.argument<String>("apiKey") ?: ""
                    val enabled = call.argument<Boolean>("enabled") ?: true
                    val model = call.argument<String>("model") ?: "gemini-2.5-flash"
                    GeminiUiAgent.saveConfig(this, apiKey, enabled, model)
                    result.success(true)
                }
                "verifyTargetsState" -> {
                    val targets = call.argument<List<String>>("targets") ?: emptyList()
                    val expectedOn = call.argument<Boolean>("expectedOn") ?: false
                    result.success(RadioController.verifyTargetsState(this, targets, expectedOn))
                }
                "requestShizukuPermission" -> {
                    RadioController.requestShizukuPermission()
                    result.success(true)
                }
                "prepareVpnGuard" -> {
                    val intent = VpnService.prepare(this)
                    if (intent != null) {
                        startActivityForResult(intent, 1003)
                        result.success(false)
                    } else {
                        result.success(true)
                    }
                }
                else -> result.notImplemented()
            }
        }
    }
}
