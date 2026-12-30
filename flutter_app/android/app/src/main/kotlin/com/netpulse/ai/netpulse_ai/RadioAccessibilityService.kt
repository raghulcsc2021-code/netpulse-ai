package com.netpulse.ai.netpulse_ai

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class RadioAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: RadioAccessibilityService? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private val pendingQueue = mutableListOf<Pair<String, Boolean>>()
    private var isProcessing = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Handled reactively during queued Quick Settings passes
    }

    override fun onInterrupt() {
        pendingQueue.clear()
        isProcessing = false
    }

    fun enqueueToggles(targets: List<String>, turnOn: Boolean) {
        handler.post {
            for (t in targets) {
                pendingQueue.add(t to turnOn)
            }
            if (!isProcessing) {
                processNextBatch()
            }
        }
    }

    private fun processNextBatch() {
        if (pendingQueue.isEmpty()) {
            isProcessing = false
            return
        }
        isProcessing = true
        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

        handler.postDelayed({
            val snapshot = pendingQueue.toList()
            pendingQueue.clear()
            val root = rootInActiveWindow
            if (root != null) {
                for ((target, turnOn) in snapshot) {
                    toggleTileIfNeeded(root, target, turnOn)
                }
            }
            handler.postDelayed({
                performGlobalAction(GLOBAL_ACTION_BACK)
                isProcessing = false
                if (pendingQueue.isNotEmpty()) {
                    processNextBatch()
                }
            }, 650)
        }, 700)
    }

    private fun toggleTileIfNeeded(root: AccessibilityNodeInfo, target: String, turnOn: Boolean) {
        val keywords = when (target) {
            "wifi" -> listOf("wi-fi", "wifi", "internet")
            "bluetooth" -> listOf("bluetooth")
            "mobile_data" -> listOf("mobile data", "cellular", "5g", "internet")
            "location" -> listOf("location", "gps")
            "airplane_mode" -> listOf("airplane mode", "flight mode")
            "hotspot" -> listOf("hotspot", "tethering")
            "nfc" -> listOf("nfc")
            else -> listOf(target)
        }

        val node = findMatchingTileNode(root, keywords) ?: return
        val desc = (node.contentDescription?.toString() ?: "").lowercase()
        val text = (node.text?.toString() ?: "").lowercase()
        val combined = "$desc $text"

        val currentlyOn = combined.contains(" on") ||
            combined.contains("enabled") ||
            combined.contains("connected") ||
            node.isChecked

        val currentlyOff = combined.contains(" off") ||
            combined.contains("disabled") ||
            (!node.isChecked && node.isCheckable)

        val shouldClick = when {
            turnOn && !currentlyOn -> true
            !turnOn && (currentlyOn || !currentlyOff) -> true
            else -> false
        }

        if (shouldClick) {
            var clickable: AccessibilityNodeInfo? = node
            while (clickable != null && !clickable.isClickable) {
                clickable = clickable.parent
            }
            clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    private fun findMatchingTileNode(
        node: AccessibilityNodeInfo,
        keywords: List<String>
    ): AccessibilityNodeInfo? {
        val desc = (node.contentDescription?.toString() ?: "").lowercase()
        val text = (node.text?.toString() ?: "").lowercase()
        if (keywords.any { kw -> desc.contains(kw) || text.contains(kw) }) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findMatchingTileNode(child, keywords)
            if (found != null) return found
        }
        return null
    }
}
