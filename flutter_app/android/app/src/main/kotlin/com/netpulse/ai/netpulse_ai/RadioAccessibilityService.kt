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

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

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
        val snapshot = pendingQueue.toList()
        pendingQueue.clear()

        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

        handler.postDelayed({
            val simpleTargets = snapshot.filter {
                it.first != "wifi" && it.first != "mobile_data" && it.first != "bluetooth"
            }
            val btTarget = snapshot.firstOrNull { it.first == "bluetooth" }
            val internetTargets = snapshot.filter {
                it.first == "wifi" || it.first == "mobile_data"
            }

            // Step 1: Toggle simple direct tiles (Location, NFC, Hotspot, Airplane Mode)
            val root = rootInActiveWindow
            if (root != null) {
                for ((target, turnOn) in simpleTargets) {
                    toggleTileIfNeeded(root, target, turnOn)
                }
            }

            // Step 2: Handle Bluetooth (supports both direct tile AND Android 14-17 Bluetooth dialog)
            handler.postDelayed({
                handleBluetoothStep(btTarget) {
                    // Step 3: Handle Wi-Fi & Mobile Data (direct tiles OR Android 12-17 Internet dialog)
                    handleInternetStep(internetTargets) {
                        finishBatch()
                    }
                }
            }, if (simpleTargets.isEmpty()) 50L else 300L)
        }, 800)
    }

    private fun handleBluetoothStep(btTarget: Pair<String, Boolean>?, onDone: () -> Unit) {
        if (btTarget == null) {
            onDone()
            return
        }
        val (_, turnOn) = btTarget
        val root = rootInActiveWindow
        if (root == null) {
            onDone()
            return
        }
        val btTile = findMatchingTileNode(root, listOf("bluetooth"))
        if (btTile == null) {
            onDone()
            return
        }
        val combined = collectSubtreeText(btTile).lowercase()
        val currentlyOn = combined.contains(" on") ||
            combined.contains("enabled") ||
            combined.contains("connected") ||
            btTile.isChecked
        val currentlyOff = combined.contains(" off") ||
            combined.contains("disabled") ||
            (!btTile.isChecked && btTile.isCheckable)

        val shouldTapTile = (turnOn && !currentlyOn) || (!turnOn && (currentlyOn || !currentlyOff))
        if (!shouldTapTile) {
            onDone()
            return
        }

        clickNodeOrParent(btTile)
        // Wait to see if Android 14-17 opened a Bluetooth Quick Settings dialog
        handler.postDelayed({
            val dialogRoot = rootInActiveWindow
            if (dialogRoot != null) {
                val switches = mutableListOf<AccessibilityNodeInfo>()
                collectCheckableNodes(dialogRoot, switches)
                val btSwitch = switches.firstOrNull { sw ->
                    val txt = collectSubtreeText(sw.parent ?: sw).lowercase()
                    txt.contains("bluetooth") || txt.contains("use bluetooth")
                }
                if (btSwitch != null) {
                    if (btSwitch.isChecked != turnOn) {
                        clickNodeOrParent(btSwitch)
                    }
                    handler.postDelayed({
                        val doneRoot = rootInActiveWindow
                        if (doneRoot != null) {
                            val doneBtn = findMatchingTileNode(doneRoot, listOf("done", "close"))
                            if (doneBtn != null) clickNodeOrParent(doneBtn)
                        }
                        handler.postDelayed(onDone, 300)
                    }, 250)
                    return@postDelayed
                }
            }
            onDone()
        }, 550)
    }

    private fun handleInternetStep(
        internetTargets: List<Pair<String, Boolean>>,
        onDone: () -> Unit
    ) {
        if (internetTargets.isEmpty()) {
            onDone()
            return
        }
        val root = rootInActiveWindow
        if (root == null) {
            onDone()
            return
        }

        val hasDirectWifi = findMatchingTileNode(root, listOf("wi-fi", "wifi")) != null
        val hasDirectData = findMatchingTileNode(root, listOf("mobile data", "cellular")) != null

        if (hasDirectWifi || hasDirectData) {
            for ((target, turnOn) in internetTargets) {
                val freshRoot = rootInActiveWindow ?: root
                toggleTileIfNeeded(freshRoot, target, turnOn)
            }
            handler.postDelayed(onDone, 300)
            return
        }

        val internetTile = findMatchingTileNode(root, listOf("internet"))
        if (internetTile == null) {
            onDone()
            return
        }

        clickNodeOrParent(internetTile)
        handler.postDelayed({
            toggleInternetSwitchesSequentially(internetTargets, 0) {
                val doneRoot = rootInActiveWindow
                if (doneRoot != null) {
                    val doneBtn = findMatchingTileNode(doneRoot, listOf("done", "close"))
                    if (doneBtn != null) clickNodeOrParent(doneBtn)
                }
                handler.postDelayed(onDone, 300)
            }
        }, 600)
    }

    private fun toggleInternetSwitchesSequentially(
        targets: List<Pair<String, Boolean>>,
        index: Int,
        onComplete: () -> Unit
    ) {
        if (index >= targets.size) {
            onComplete()
            return
        }
        val (target, turnOn) = targets[index]
        val panelRoot = rootInActiveWindow
        if (panelRoot != null) {
            toggleSwitchInPanel(panelRoot, target, turnOn)
        }
        handler.postDelayed({
            toggleInternetSwitchesSequentially(targets, index + 1, onComplete)
        }, 320)
    }

    private fun finishBatch() {
        handler.postDelayed({
            performGlobalAction(GLOBAL_ACTION_BACK)
            handler.postDelayed({
                performGlobalAction(GLOBAL_ACTION_BACK)
                isProcessing = false
                if (pendingQueue.isNotEmpty()) {
                    processNextBatch()
                }
            }, 320)
        }, 350)
    }

    private fun toggleSwitchInPanel(root: AccessibilityNodeInfo, target: String, turnOn: Boolean) {
        val keywords = when (target) {
            "wifi" -> listOf("wi-fi", "wifi")
            "mobile_data" -> listOf("mobile data", "cellular", "5g", "4g", "lte", "sim")
            else -> listOf(target)
        }
        val switches = mutableListOf<AccessibilityNodeInfo>()
        collectCheckableNodes(root, switches)
        for (sw in switches) {
            val rowText = collectSubtreeText(sw.parent ?: sw).lowercase()
            if (keywords.any { rowText.contains(it) }) {
                if (sw.isChecked != turnOn) {
                    clickNodeOrParent(sw)
                    break
                }
            }
        }
    }

    private fun collectCheckableNodes(node: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        if (node.isCheckable) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectCheckableNodes(child, out)
        }
    }

    private fun collectSubtreeText(node: AccessibilityNodeInfo?): String {
        if (node == null) return ""
        val sb = StringBuilder()
        node.text?.let { sb.append(it).append(' ') }
        node.contentDescription?.let { sb.append(it).append(' ') }
        for (i in 0 until node.childCount) {
            sb.append(collectSubtreeText(node.getChild(i)))
        }
        return sb.toString()
    }

    private fun toggleTileIfNeeded(root: AccessibilityNodeInfo, target: String, turnOn: Boolean) {
        val keywords = when (target) {
            "wifi" -> listOf("wi-fi", "wifi")
            "bluetooth" -> listOf("bluetooth")
            "mobile_data" -> listOf("mobile data", "cellular", "5g")
            "location" -> listOf("location", "gps")
            "airplane_mode" -> listOf("airplane mode", "flight mode")
            "hotspot" -> listOf("hotspot", "tethering")
            "nfc" -> listOf("nfc")
            else -> listOf(target)
        }

        val node = findMatchingTileNode(root, keywords)
        if (node == null) {
            if (GeminiUiAgent.isEnabled(this)) {
                GeminiUiAgent.decideClickAsync(this, root, listOf(target), turnOn) { aiNode ->
                    if (aiNode != null) {
                        handler.post { clickNodeOrParent(aiNode) }
                    }
                }
            }
            return
        }
        val combined = collectSubtreeText(node).lowercase()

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
            clickNodeOrParent(node)
        }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo) {
        var clickable: AccessibilityNodeInfo? = node
        while (clickable != null && !clickable.isClickable) {
            clickable = clickable.parent
        }
        clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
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
