package com.netpulse.ai.netpulse_ai

import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor

class NetPulseVpnGuardService : VpnService() {

    companion object {
        const val ACTION_START = "com.netpulse.ai.VPN_GUARD_START"
        const val ACTION_STOP = "com.netpulse.ai.VPN_GUARD_STOP"

        @Volatile
        var isActive: Boolean = false

        @Volatile
        var onStateChanged: (() -> Unit)? = null
    }

    private var vpnInterface: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopGuard()
            return START_NOT_STICKY
        }

        if (vpnInterface == null) {
            try {
                val builder = Builder()
                    .setSession("NetPulse AI Virtual Radio Guard")
                    .addAddress("10.255.255.1", 32)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer("127.0.0.1")
                vpnInterface = builder.establish()
                isActive = vpnInterface != null
            } catch (_: Exception) {
                isActive = false
            }
            onStateChanged?.invoke()
        }
        return START_STICKY
    }

    private fun stopGuard() {
        try {
            vpnInterface?.close()
        } catch (_: Exception) {
        }
        vpnInterface = null
        val changed = isActive
        isActive = false
        if (changed) {
            onStateChanged?.invoke()
        }
        stopSelf()
    }

    override fun onDestroy() {
        stopGuard()
        super.onDestroy()
    }
}
