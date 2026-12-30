package com.netpulse.ai.netpulse_ai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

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

    private fun getQuickSettingsRoots(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            val winList = windows
            for (w in winList) {
                val r = w.root ?: continue
                if (r.packageName?.toString() == "com.android.systemui" ||
                    w.type == AccessibilityWindowInfo.TYPE_SYSTEM
                ) {
                    roots.add(r)
                }
            }
            for (w in winList) {
                val r = w.root ?: continue
                if (!roots.contains(r)) {
                    roots.add(r)
                }
            }
        } catch (_: Exception) {
        }
        rootInActiveWindow?.let {
            if (!roots.contains(it)) roots.add(it)
        }
        return roots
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

            processSimpleTilesSequentially(simpleTargets, 0) {
                handleBluetoothStep(btTarget) {
                    handleInternetStep(internetTargets) {
                        finishBatch()
                    }
                }
            }
        }, 350)
    }

    private fun processSimpleTilesSequentially(
        targets: List<Pair<String, Boolean>>,
        index: Int,
        onComplete: () -> Unit
    ) {
        if (index >= targets.size) {
            onComplete()
            return
        }
        val (target, turnOn) = targets[index]
        val roots = getQuickSettingsRoots()
        var tapped = false
        for (root in roots) {
            if (toggleTileIfNeeded(root, target, turnOn)) {
                tapped = true
                break
            }
        }
        if (!tapped && roots.isNotEmpty() && GeminiUiAgent.isEnabled(this)) {
            GeminiUiAgent.decideClickAsync(this, roots.first(), listOf(target), turnOn) { aiNode ->
                handler.post {
                    if (aiNode != null) pressTileWithTouch(aiNode)
                    handler.postDelayed({
                        processSimpleTilesSequentially(targets, index + 1, onComplete)
                    }, 120)
                }
            }
            return
        }
        handler.postDelayed({
            processSimpleTilesSequentially(targets, index + 1, onComplete)
        }, if (tapped) 120L else 0L)
    }

    private fun handleBluetoothStep(btTarget: Pair<String, Boolean>?, onDone: () -> Unit) {
        if (btTarget == null) {
            onDone()
            return
        }
        val (_, turnOn) = btTarget
        val roots = getQuickSettingsRoots()
        var btTile: AccessibilityNodeInfo? = null
        for (root in roots) {
            btTile = findMatchingTileNode(root, listOf("bluetooth"))
            if (btTile != null) break
        }
        if (btTile == null) {
            onDone()
            return
        }

        val combined = collectSubtreeText(btTile).lowercase()
        val currentlyOn = combined.contains(" on") ||
            combined.contains("enabled") ||
            combined.contains("connected") ||
            (btTile.isCheckable && btTile.isChecked)
        val currentlyOff = combined.contains(" off") ||
            combined.contains("disabled") ||
            (btTile.isCheckable && !btTile.isChecked)

        val shouldTapTile = (turnOn && !currentlyOn) || (!turnOn && (currentlyOn || !currentlyOff))
        if (!shouldTapTile) {
            onDone()
            return
        }

        pressTileWithTouch(btTile)

        // Check if Android 14-17 opened a Bluetooth Quick Settings dialog
        handler.postDelayed({
            val dialogRoots = getQuickSettingsRoots()
            for (dRoot in dialogRoots) {
                val switches = mutableListOf<AccessibilityNodeInfo>()
                collectCheckableNodes(dRoot, switches)
                val btSwitch = switches.firstOrNull { sw ->
                    val txt = getSwitchRowText(sw)
                    txt.contains("bluetooth") || txt.contains("use bluetooth")
                }
                if (btSwitch != null) {
                    if (btSwitch.isChecked != turnOn) {
                        pressSwitchOrTouch(btSwitch)
                    }
                    handler.postDelayed({
                        for (r in getQuickSettingsRoots()) {
                            val doneBtn = findMatchingTileNode(r, listOf("done", "close"))
                            if (doneBtn != null) {
                                pressTileWithTouch(doneBtn)
                                break
                            }
                        }
                        handler.postDelayed(onDone, 140)
                    }, 140)
                    return@postDelayed
                }
            }
            onDone()
        }, 280)
    }

    private fun handleInternetStep(
        internetTargets: List<Pair<String, Boolean>>,
        onDone: () -> Unit
    ) {
        if (internetTargets.isEmpty()) {
            onDone()
            return
        }
        val roots = getQuickSettingsRoots()
        if (roots.isEmpty()) {
            onDone()
            return
        }

        var internetTile: AccessibilityNodeInfo? = null
        for (root in roots) {
            internetTile = findMatchingTileNode(root, listOf("internet"))
            if (internetTile != null) break
        }

        if (internetTile != null) {
            pressTileWithTouch(internetTile)
            handler.postDelayed({
                toggleInternetSwitchesSequentially(internetTargets, 0) {
                    for (r in getQuickSettingsRoots()) {
                        val doneBtn = findMatchingTileNode(r, listOf("done", "close"))
                        if (doneBtn != null) {
                            pressTileWithTouch(doneBtn)
                            break
                        }
                    }
                    handler.postDelayed(onDone, 140)
                }
            }, 320)
            return
        }

        toggleDirectInternetSequentially(internetTargets, 0, onDone)
    }

    private fun toggleDirectInternetSequentially(
        targets: List<Pair<String, Boolean>>,
        index: Int,
        onComplete: () -> Unit
    ) {
        if (index >= targets.size) {
            onComplete()
            return
        }
        val (target, turnOn) = targets[index]
        var tapped = false
        for (root in getQuickSettingsRoots()) {
            if (toggleTileIfNeeded(root, target, turnOn)) {
                tapped = true
                break
            }
        }
        handler.postDelayed({
            toggleDirectInternetSequentially(targets, index + 1, onComplete)
        }, if (tapped) 120L else 0L)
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
        for (panelRoot in getQuickSettingsRoots()) {
            if (toggleSwitchInPanel(panelRoot, target, turnOn)) {
                break
            }
        }
        handler.postDelayed({
            toggleInternetSwitchesSequentially(targets, index + 1, onComplete)
        }, 140)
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
            }, 120)
        }, 120)
    }

    private fun getSwitchRowText(sw: AccessibilityNodeInfo): String {
        val row = sw.parent?.parent ?: sw.parent ?: sw
        return (collectSubtreeText(row) + " " + collectSubtreeText(sw)).lowercase()
    }

    private fun toggleSwitchInPanel(root: AccessibilityNodeInfo, target: String, turnOn: Boolean): Boolean {
        val keywords = when (target) {
            "wifi" -> listOf("wi-fi", "wifi")
            "mobile_data" -> listOf("mobile data", "cellular", "5g", "4g", "lte", "sim")
            else -> listOf(target)
        }
        val switches = mutableListOf<AccessibilityNodeInfo>()
        collectCheckableNodes(root, switches)
        for (sw in switches) {
            val rowText = getSwitchRowText(sw)
            if (keywords.any { rowText.contains(it) }) {
                if (sw.isChecked != turnOn) {
                    pressSwitchOrTouch(sw)
                    return true
                }
                return false
            }
        }
        return false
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

    private fun toggleTileIfNeeded(root: AccessibilityNodeInfo, target: String, turnOn: Boolean): Boolean {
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

        val node = findMatchingTileNode(root, keywords) ?: return false
        val combined = collectSubtreeText(node).lowercase()

        val currentlyOn = combined.contains(" on") ||
            combined.contains("enabled") ||
            combined.contains("connected") ||
            (node.isCheckable && node.isChecked)

        val currentlyOff = combined.contains(" off") ||
            combined.contains("disabled") ||
            (node.isCheckable && !node.isChecked)

        val shouldClick = when {
            turnOn && !currentlyOn -> true
            !turnOn && (currentlyOn || !currentlyOff) -> true
            else -> false
        }

        if (shouldClick) {
            pressTileWithTouch(node)
            return true
        }
        return false
    }

    private fun pressSwitchOrTouch(node: AccessibilityNodeInfo) {
        var clickable: AccessibilityNodeInfo? = node
        while (clickable != null && !clickable.isClickable) {
            clickable = clickable.parent
        }
        val clicked = clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        if (!clicked) {
            pressTileWithTouch(node)
        }
    }

    private fun pressTileWithTouch(node: AccessibilityNodeInfo) {
        // Walk up to the clickable tile container so bounds are the exact tile center
        var targetNode: AccessibilityNodeInfo = node
        var p: AccessibilityNodeInfo? = node
        while (p != null) {
            if (p.isClickable) {
                targetNode = p
                break
            }
            p = p.parent
        }

        val rect = Rect()
        targetNode.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) {
            node.getBoundsInScreen(rect)
        }
        if (rect.width() > 0 && rect.height() > 0) {
            val cx = rect.centerX().toFloat()
            val cy = rect.centerY().toFloat()
            val path = Path().apply { moveTo(cx, cy) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 25)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(gesture, null, null)
            if (dispatched) return
        }
        targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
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
