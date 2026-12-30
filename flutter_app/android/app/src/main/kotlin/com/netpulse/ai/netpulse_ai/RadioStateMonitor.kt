package com.netpulse.ai.netpulse_ai

import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import io.flutter.plugin.common.EventChannel

class RadioStateMonitor(private val context: Context) : EventChannel.StreamHandler {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var eventSink: EventChannel.EventSink? = null
    private var registered = false

    private val debounceRunnable = Runnable {
        emitStatus()
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            scheduleEmitStatus()
        }
    }

    private val settingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            scheduleEmitStatus()
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = scheduleEmitStatus()
        override fun onLost(network: Network) = scheduleEmitStatus()
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: android.net.NetworkCapabilities) {
            scheduleEmitStatus()
        }
    }

    override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
        eventSink = events
        startMonitoring()
        emitStatus()
    }

    override fun onCancel(arguments: Any?) {
        eventSink = null
        stopMonitoring()
    }

    fun emitStatusNow() {
        mainHandler.post { emitStatus() }
    }

    private fun scheduleEmitStatus() {
        mainHandler.removeCallbacks(debounceRunnable)
        mainHandler.postDelayed(debounceRunnable, 120L)
    }

    private fun emitStatus() {
        val sink = eventSink ?: return
        try {
            val status = RadioController.getDeviceStatus(context)
            sink.success(
                mapOf(
                    "type" to "status",
                    "status" to status
                )
            )
        } catch (_: Exception) {
        }
    }

    private fun emitAutomation(phase: String, message: String, results: Map<String, String>) {
        mainHandler.post {
            val sink = eventSink ?: return@post
            try {
                sink.success(
                    mapOf(
                        "type" to "automation",
                        "phase" to phase,
                        "message" to message,
                        "results" to results,
                        "status" to RadioController.getDeviceStatus(context)
                    )
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun startMonitoring() {
        if (registered) return
        registered = true

        val filter = IntentFilter().apply {
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction("android.net.wifi.WIFI_AP_STATE_CHANGED")
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(LocationManager.MODE_CHANGED_ACTION)
            addAction(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }

        try {
            ContextCompat.registerReceiver(
                context,
                stateReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
        } catch (_: Exception) {
        }

        try {
            val cr = context.contentResolver
            val uris = listOf(
                Settings.Global.getUriFor(Settings.Global.WIFI_ON),
                Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON),
                Settings.Global.getUriFor(Settings.Global.BLUETOOTH_ON),
                Settings.Global.getUriFor("mobile_data"),
                Settings.Global.getUriFor("mobile_data0"),
                Settings.Global.getUriFor("mobile_data1"),
                Settings.Secure.getUriFor(Settings.Secure.LOCATION_MODE)
            )
            for (uri in uris) {
                if (uri != null) {
                    cr.registerContentObserver(uri, false, settingsObserver)
                }
            }
        } catch (_: Exception) {
        }

        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.registerNetworkCallback(NetworkRequest.Builder().build(), networkCallback)
        } catch (_: Exception) {
        }

        RadioAccessibilityService.onServiceConnectionChanged = { scheduleEmitStatus() }
        RadioAccessibilityService.onSystemUiStateHint = { scheduleEmitStatus() }
        RadioAccessibilityService.onAutomationEvent = { phase, msg, results ->
            emitAutomation(phase, msg, results)
        }
        NetPulseVpnGuardService.onStateChanged = { scheduleEmitStatus() }
    }

    fun stopMonitoring() {
        if (!registered) return
        registered = false
        mainHandler.removeCallbacks(debounceRunnable)

        try {
            context.unregisterReceiver(stateReceiver)
        } catch (_: Exception) {
        }
        try {
            context.contentResolver.unregisterContentObserver(settingsObserver)
        } catch (_: Exception) {
        }
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }

        RadioAccessibilityService.onServiceConnectionChanged = null
        RadioAccessibilityService.onSystemUiStateHint = null
        RadioAccessibilityService.onAutomationEvent = null
        NetPulseVpnGuardService.onStateChanged = null
    }
}
