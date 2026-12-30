package com.netpulse.ai.netpulse_ai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

class RadioAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: RadioAccessibilityService? = null

        @Volatile
        var onServiceConnectionChanged: ((Boolean) -> Unit)? = null

        @Volatile
        var onAutomationEvent: ((phase: String, message: String, results: Map<String, String>) -> Unit)? = null

        @Volatile
        var onSystemUiStateHint: (() -> Unit)? = null
    }

    private data class BatchRequest(
        val targets: List<Pair<String, Boolean>>,
        val onComplete: ((Map<String, String>) -> Unit)?
    )

    private val handler = Handler(Looper.getMainLooper())
    private val pendingBatches = mutableListOf<BatchRequest>()
    private var isProcessing = false
    private var lastEventHintMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        onServiceConnectionChanged?.invoke(true)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        onServiceConnectionChanged?.invoke(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        onServiceConnectionChanged?.invoke(false)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == "com.android.systemui" || pkg == "com.android.settings") {
            val now = System.currentTimeMillis()
            if (now - lastEventHintMs > 400L) {
                lastEventHintMs = now
                onSystemUiStateHint?.invoke()
            }
        }
    }

    override fun onInterrupt() {
        pendingBatches.clear()
        isProcessing = false
        onAutomationEvent?.invoke("idle", "Automation interrupted", emptyMap())
    }

    fun enqueueToggles(
        targets: List<String>,
        turnOn: Boolean,
        onComplete: ((Map<String, String>) -> Unit)? = null
    ) {
        handler.post {
            val filtered = targets.distinct().map { it to turnOn }
            if (filtered.isEmpty()) {
                onComplete?.invoke(emptyMap())
                return@post
            }
            pendingBatches.add(BatchRequest(filtered, onComplete))
            if (!isProcessing) {
                processNextBatch()
            }
        }
    }

    private fun isTargetAlreadyDesired(target: String, turnOn: Boolean): Boolean {
        val hw = RadioController.getTargetHardwareState(this, target) ?: return false
        return hw == turnOn
    }

    private fun getSystemUiRoots(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            val winList = windows ?: emptyList()
            // Strictly prioritize SystemUI windows (Quick Settings shade & QS dialogs)
            for (w in winList) {
                val r = w.root ?: continue
                val pkg = r.packageName?.toString() ?: ""
                if (pkg == "com.android.systemui" || pkg == "com.android.settings") {
                    roots.add(r)
                }
            }
            // Some OEMs render QS dialogs inside TYPE_APPLICATION_OVERLAY / TYPE_SYSTEM
            if (roots.isEmpty()) {
                for (w in winList) {
                    val r = w.root ?: continue
                    val pkg = r.packageName?.toString() ?: ""
                    if (pkg != packageName &&
                        (w.type == AccessibilityWindowInfo.TYPE_SYSTEM ||
                            w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)
                    ) {
                        roots.add(r)
                    }
                }
            }
        } catch (_: Exception) {
        }
        rootInActiveWindow?.let { r ->
            val pkg = r.packageName?.toString() ?: ""
            if (pkg != packageName && !roots.contains(r)) {
                roots.add(r)
            }
        }
        return roots
    }

    private fun waitForSystemUiReady(
        attempt: Int,
        maxAttempts: Int,
        onReady: () -> Unit
    ) {
        val roots = getSystemUiRoots()
        val hasQsContent = roots.any { root ->
            findMatchingTileNode(root, listOf("wi-fi", "wifi", "internet", "bluetooth", "airplane", "location")) != null
        }
        if (hasQsContent || attempt >= maxAttempts) {
            onReady()
            return
        }
        handler.postDelayed({
            waitForSystemUiReady(attempt + 1, maxAttempts, onReady)
        }, 90L)
    }

    private fun waitForHardwareState(
        target: String,
        expectedOn: Boolean,
        attempt: Int,
        maxAttempts: Int,
        onDone: (matched: Boolean) -> Unit
    ) {
        val hw = RadioController.getTargetHardwareState(this, target)
        if (hw != null && hw == expectedOn) {
            onDone(true)
            return
        }
        if (attempt >= maxAttempts) {
            onDone(hw == expectedOn)
            return
        }
        handler.postDelayed({
            waitForHardwareState(target, expectedOn, attempt + 1, maxAttempts, onDone)
        }, 120L)
    }

    private fun processNextBatch() {
        if (pendingBatches.isEmpty()) {
            isProcessing = false
            return
        }
        isProcessing = true
        val batch = pendingBatches.removeAt(0)
        val batchResults = mutableMapOf<String, String>()

        // Re-check hardware state right before opening Quick Settings.
        val needed = mutableListOf<Pair<String, Boolean>>()
        for ((target, turnOn) in batch.targets) {
            if (isTargetAlreadyDesired(target, turnOn)) {
                batchResults[target] = if (turnOn) "already_on" else "already_off"
            } else {
                needed.add(target to turnOn)
            }
        }

        if (needed.isEmpty()) {
            onAutomationEvent?.invoke("completed", "All required hardware already in target state", batchResults)
            batch.onComplete?.invoke(batchResults)
            isProcessing = false
            if (pendingBatches.isNotEmpty()) {
                handler.post { processNextBatch() }
            }
            return
        }

        val labelList = needed.joinToString(", ") { it.first.replace("_", " ").uppercase() }
        val actionWord = if (needed.first().second) "ON" else "OFF"
        onAutomationEvent?.invoke("running", "Automating $actionWord for: $labelList", batchResults)

        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

        waitForSystemUiReady(0, 14) {
            val simpleTargets = needed.filter {
                it.first != "wifi" && it.first != "mobile_data" && it.first != "bluetooth"
            }
            val btTarget = needed.firstOrNull { it.first == "bluetooth" }
            val internetTargets = needed.filter {
                it.first == "wifi" || it.first == "mobile_data"
            }

            // First try on page 1; if any simple tile isn't found, swipe to page 2 once and retry missing tiles.
            processSimpleTilesSequentially(simpleTargets, 0, batchResults, allowSwipeForMissing = true) {
                handleBluetoothStep(btTarget, batchResults) {
                    handleInternetStep(internetTargets, batchResults) {
                        finishBatch(batchResults, batch.onComplete)
                    }
                }
            }
        }
    }

    private fun swipeQuickSettings(horizontalNext: Boolean, onDone: () -> Unit) {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val path = Path().apply {
            if (horizontalNext) {
                moveTo(w * 0.82f, h * 0.28f)
                lineTo(w * 0.18f, h * 0.28f)
            } else {
                // Vertical expand pull-down inside Quick Settings
                moveTo(w * 0.50f, h * 0.16f)
                lineTo(w * 0.50f, h * 0.55f)
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 220)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(gesture, null, null)
        if (!ok) {
            onDone()
            return
        }
        handler.postDelayed(onDone, 360L)
    }

    private fun processSimpleTilesSequentially(
        targets: List<Pair<String, Boolean>>,
        index: Int,
        batchResults: MutableMap<String, String>,
        allowSwipeForMissing: Boolean,
        onComplete: () -> Unit
    ) {
        if (index >= targets.size) {
            onComplete()
            return
        }
        val (target, turnOn) = targets[index]

        // Hardware-state gate right before touching UI.
        if (isTargetAlreadyDesired(target, turnOn)) {
            batchResults[target] = if (turnOn) "already_on" else "already_off"
            processSimpleTilesSequentially(targets, index + 1, batchResults, allowSwipeForMissing, onComplete)
            return
        }

        val roots = getSystemUiRoots()
        val tile = findTargetTile(roots, target)

        if (tile == null) {
            if (allowSwipeForMissing) {
                // Some OEMs keep Location / NFC / Hotspot on QS page 2 or expanded shade.
                swipeQuickSettings(horizontalNext = true) {
                    val page2Tile = findTargetTile(getSystemUiRoots(), target)
                    if (page2Tile != null) {
                        tapAndVerifySimpleTile(page2Tile, target, turnOn, batchResults) {
                            processSimpleTilesSequentially(targets, index + 1, batchResults, false, onComplete)
                        }
                    } else if (roots.isNotEmpty() && GeminiUiAgent.isEnabled(this)) {
                        runGeminiFallback(roots.first(), target, turnOn, batchResults) {
                            processSimpleTilesSequentially(targets, index + 1, batchResults, false, onComplete)
                        }
                    } else {
                        batchResults[target] = "tile_not_found"
                        processSimpleTilesSequentially(targets, index + 1, batchResults, false, onComplete)
                    }
                }
                return
            }

            if (roots.isNotEmpty() && GeminiUiAgent.isEnabled(this)) {
                runGeminiFallback(roots.first(), target, turnOn, batchResults) {
                    processSimpleTilesSequentially(targets, index + 1, batchResults, false, onComplete)
                }
                return
            }
            batchResults[target] = "tile_not_found"
            processSimpleTilesSequentially(targets, index + 1, batchResults, false, onComplete)
            return
        }

        tapAndVerifySimpleTile(tile, target, turnOn, batchResults) {
            processSimpleTilesSequentially(targets, index + 1, batchResults, allowSwipeForMissing, onComplete)
        }
    }

    private fun tapAndVerifySimpleTile(
        tile: AccessibilityNodeInfo,
        target: String,
        turnOn: Boolean,
        batchResults: MutableMap<String, String>,
        onDone: () -> Unit
    ) {
        val hw = RadioController.getTargetHardwareState(this, target)
        if (hw != null && hw == turnOn) {
            batchResults[target] = if (turnOn) "already_on" else "already_off"
            onDone()
            return
        }

        // Only rely on UI node checked/state when hardware state is unreadable (e.g. Hotspot on Android 13+)
        if (hw == null) {
            val nodeState = readNodeCheckedState(tile)
            if (nodeState != null && nodeState == turnOn) {
                batchResults[target] = if (turnOn) "already_on" else "already_off"
                onDone()
                return
            }
            if (nodeState == null && !turnOn) {
                // Ambiguous unreadable tile: don't blindly toggle it ON
                batchResults[target] = "state_unknown_skipped"
                onDone()
                return
            }
        }

        onAutomationEvent?.invoke(
            "running",
            "Toggling ${target.replace("_", " ").uppercase()} ${if (turnOn) "ON" else "OFF"}...",
            batchResults
        )
        pressTileWithTouch(tile)

        waitForHardwareState(target, turnOn, 0, 5) { matched ->
            if (matched) {
                batchResults[target] = "toggled_accessibility"
                onDone()
            } else {
                // Check for OEM confirmation dialog (e.g. Airplane Mode / NFC / Location)
                val confirmed = tryConfirmDialog(turnOn)
                if (confirmed) {
                    waitForHardwareState(target, turnOn, 0, 5) { confirmedMatch ->
                        batchResults[target] = if (confirmedMatch) "toggled_accessibility" else "toggle_unverified"
                        onDone()
                    }
                } else {
                    batchResults[target] = if (hw == null) "toggled_accessibility" else "toggle_unverified"
                    onDone()
                }
            }
        }
    }

    private fun runGeminiFallback(
        root: AccessibilityNodeInfo,
        target: String,
        turnOn: Boolean,
        batchResults: MutableMap<String, String>,
        onDone: () -> Unit
    ) {
        GeminiUiAgent.decideClickAsync(this, root, listOf(target), turnOn) { aiNode ->
            handler.post {
                if (aiNode != null && !isTargetAlreadyDesired(target, turnOn)) {
                    pressTileWithTouch(aiNode)
                    waitForHardwareState(target, turnOn, 0, 5) { matched ->
                        batchResults[target] = if (matched) "toggled_ai_agent" else "toggle_unverified"
                        onDone()
                    }
                } else {
                    batchResults[target] = if (isTargetAlreadyDesired(target, turnOn)) {
                        if (turnOn) "already_on" else "already_off"
                    } else {
                        "tile_not_found"
                    }
                    onDone()
                }
            }
        }
    }

    private fun tryConfirmDialog(turnOn: Boolean): Boolean {
        val keywords = if (turnOn) {
            listOf("turn on", "enable", "ok", "allow")
        } else {
            listOf("turn off", "disable", "ok")
        }
        for (root in getSystemUiRoots()) {
            val btn = findClickableTextNode(root, keywords)
            if (btn != null) {
                pressTileWithTouch(btn)
                return true
            }
        }
        return false
    }

    private fun handleBluetoothStep(
        btTarget: Pair<String, Boolean>?,
        batchResults: MutableMap<String, String>,
        onDone: () -> Unit
    ) {
        if (btTarget == null) {
            onDone()
            return
        }
        val (_, turnOn) = btTarget
        if (isTargetAlreadyDesired("bluetooth", turnOn)) {
            batchResults["bluetooth"] = if (turnOn) "already_on" else "already_off"
            onDone()
            return
        }

        val btTile = findTargetTile(getSystemUiRoots(), "bluetooth")
        if (btTile == null) {
            // Try page 2 once in case Bluetooth tile was moved
            swipeQuickSettings(horizontalNext = true) {
                val p2Tile = findTargetTile(getSystemUiRoots(), "bluetooth")
                if (p2Tile == null) {
                    batchResults["bluetooth"] = "tile_not_found"
                    onDone()
                } else {
                    executeBluetoothTileTap(p2Tile, turnOn, batchResults, onDone)
                }
            }
            return
        }
        executeBluetoothTileTap(btTile, turnOn, batchResults, onDone)
    }

    private fun executeBluetoothTileTap(
        btTile: AccessibilityNodeInfo,
        turnOn: Boolean,
        batchResults: MutableMap<String, String>,
        onDone: () -> Unit
    ) {
        if (isTargetAlreadyDesired("bluetooth", turnOn)) {
            batchResults["bluetooth"] = if (turnOn) "already_on" else "already_off"
            onDone()
            return
        }
        onAutomationEvent?.invoke(
            "running",
            "Turning Bluetooth ${if (turnOn) "ON" else "OFF"}...",
            batchResults
        )
        pressTileWithTouch(btTile)

        // Wait up to ~360ms: direct-toggle OEMs flip BT hardware immediately;
        // Android 14-17 Pixel/AOSP opens a Bluetooth QS dialog with a switch.
        waitForHardwareState("bluetooth", turnOn, 0, 3) { matched ->
            if (matched) {
                batchResults["bluetooth"] = "toggled_accessibility"
                onDone()
                return@waitForHardwareState
            }
            // Check for Android 14-17 Bluetooth QS dialog
            val dialogSw = findSwitchInRoots(getSystemUiRoots(), "bluetooth")
            if (dialogSw != null) {
                val swState = readNodeCheckedState(dialogSw)
                if (swState == null || swState != turnOn) {
                    pressSwitchOrTouch(dialogSw)
                }
                waitForHardwareState("bluetooth", turnOn, 0, 6) { dialogMatched ->
                    batchResults["bluetooth"] = if (dialogMatched) "toggled_accessibility" else "toggle_unverified"
                    tapDoneButtonIfPresent {
                        onDone()
                    }
                }
            } else {
                // Poll a bit longer in case hardware radio transition is slow
                waitForHardwareState("bluetooth", turnOn, 0, 5) { lateMatched ->
                    batchResults["bluetooth"] = if (lateMatched) "toggled_accessibility" else "toggle_unverified"
                    onDone()
                }
            }
        }
    }

    private fun handleInternetStep(
        internetTargets: List<Pair<String, Boolean>>,
        batchResults: MutableMap<String, String>,
        onDone: () -> Unit
    ) {
        if (internetTargets.isEmpty()) {
            onDone()
            return
        }
        val needed = mutableListOf<Pair<String, Boolean>>()
        for ((t, turnOn) in internetTargets) {
            if (isTargetAlreadyDesired(t, turnOn)) {
                batchResults[t] = if (turnOn) "already_on" else "already_off"
            } else {
                needed.add(t to turnOn)
            }
        }
        if (needed.isEmpty()) {
            onDone()
            return
        }

        val roots = getSystemUiRoots()
        if (roots.isEmpty()) {
            for ((t, _) in needed) batchResults[t] = "systemui_unavailable"
            onDone()
            return
        }

        val internetTile = findTargetTile(roots, "internet")
        if (internetTile != null) {
            onAutomationEvent?.invoke("running", "Opening Internet panel for Wi-Fi / Mobile Data...", batchResults)
            pressTileWithTouch(internetTile)
            waitForInternetPanel(0, 10) {
                toggleInternetSwitchesSequentially(needed, 0, batchResults) {
                    tapDoneButtonIfPresent {
                        onDone()
                    }
                }
            }
            return
        }

        // OEMs with standalone Wi-Fi and Mobile Data tiles (Samsung, Xiaomi, OnePlus)
        toggleDirectInternetSequentially(needed, 0, batchResults, onDone)
    }

    private fun waitForInternetPanel(attempt: Int, maxAttempts: Int, onReady: () -> Unit) {
        val roots = getSystemUiRoots()
        val hasSwitch = roots.any { root ->
            val switches = mutableListOf<AccessibilityNodeInfo>()
            collectCheckableNodes(root, switches)
            switches.isNotEmpty() || findClickableTextNode(root, listOf("done")) != null
        }
        if (hasSwitch || attempt >= maxAttempts) {
            onReady()
            return
        }
        handler.postDelayed({
            waitForInternetPanel(attempt + 1, maxAttempts, onReady)
        }, 100L)
    }

    private fun toggleDirectInternetSequentially(
        targets: List<Pair<String, Boolean>>,
        index: Int,
        batchResults: MutableMap<String, String>,
        onComplete: () -> Unit
    ) {
        if (index >= targets.size) {
            onComplete()
            return
        }
        val (target, turnOn) = targets[index]
        if (isTargetAlreadyDesired(target, turnOn)) {
            batchResults[target] = if (turnOn) "already_on" else "already_off"
            toggleDirectInternetSequentially(targets, index + 1, batchResults, onComplete)
            return
        }

        val tile = findTargetTile(getSystemUiRoots(), target)
        if (tile == null) {
            batchResults[target] = "tile_not_found"
            toggleDirectInternetSequentially(targets, index + 1, batchResults, onComplete)
            return
        }

        onAutomationEvent?.invoke(
            "running",
            "Toggling ${target.replace("_", " ").uppercase()} ${if (turnOn) "ON" else "OFF"}...",
            batchResults
        )
        pressTileWithTouch(tile)
        waitForHardwareState(target, turnOn, 0, 6) { matched ->
            batchResults[target] = if (matched) "toggled_accessibility" else "toggle_unverified"
            toggleDirectInternetSequentially(targets, index + 1, batchResults, onComplete)
        }
    }

    private fun toggleInternetSwitchesSequentially(
        targets: List<Pair<String, Boolean>>,
        index: Int,
        batchResults: MutableMap<String, String>,
        onComplete: () -> Unit
    ) {
        if (index >= targets.size) {
            onComplete()
            return
        }
        val (target, turnOn) = targets[index]
        if (isTargetAlreadyDesired(target, turnOn)) {
            batchResults[target] = if (turnOn) "already_on" else "already_off"
            toggleInternetSwitchesSequentially(targets, index + 1, batchResults, onComplete)
            return
        }

        val sw = findSwitchInRoots(getSystemUiRoots(), target)
        if (sw == null) {
            batchResults[target] = "switch_not_found"
            toggleInternetSwitchesSequentially(targets, index + 1, batchResults, onComplete)
            return
        }

        onAutomationEvent?.invoke(
            "running",
            "Switching ${target.replace("_", " ").uppercase()} ${if (turnOn) "ON" else "OFF"}...",
            batchResults
        )
        pressSwitchOrTouch(sw)
        waitForHardwareState(target, turnOn, 0, 6) { matched ->
            if (matched) {
                batchResults[target] = "toggled_accessibility"
                toggleInternetSwitchesSequentially(targets, index + 1, batchResults, onComplete)
            } else {
                // Handle confirmation dialog (e.g., "Turn off mobile data?" on some OEMs)
                val confirmed = tryConfirmDialog(turnOn)
                if (confirmed) {
                    waitForHardwareState(target, turnOn, 0, 6) { cMatch ->
                        batchResults[target] = if (cMatch) "toggled_accessibility" else "toggle_unverified"
                        toggleInternetSwitchesSequentially(targets, index + 1, batchResults, onComplete)
                    }
                } else {
                    batchResults[target] = "toggle_unverified"
                    toggleInternetSwitchesSequentially(targets, index + 1, batchResults, onComplete)
                }
            }
        }
    }

    private fun tapDoneButtonIfPresent(onDone: () -> Unit) {
        var tapped = false
        for (r in getSystemUiRoots()) {
            val doneBtn = findClickableTextNode(r, listOf("done", "close"))
            if (doneBtn != null) {
                pressTileWithTouch(doneBtn)
                tapped = true
                break
            }
        }
        handler.postDelayed(onDone, if (tapped) 220L else 60L)
    }

    private fun finishBatch(
        batchResults: Map<String, String>,
        onComplete: ((Map<String, String>) -> Unit)?
    ) {
        handler.postDelayed({
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            } else {
                // Only send BACK if SystemUI is still the active/foreground window
                val activePkg = rootInActiveWindow?.packageName?.toString()
                if (activePkg == "com.android.systemui") {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
            }
            handler.postDelayed({
                onAutomationEvent?.invoke("completed", "Automation finished", batchResults)
                onComplete?.invoke(batchResults)
                isProcessing = false
                if (pendingBatches.isNotEmpty()) {
                    processNextBatch()
                }
            }, 220L)
        }, 120L)
    }

    private fun findSwitchInRoots(roots: List<AccessibilityNodeInfo>, target: String): AccessibilityNodeInfo? {
        for (root in roots) {
            val sw = findSwitchInPanel(root, target)
            if (sw != null) return sw
        }
        return null
    }

    private fun getSwitchRowText(sw: AccessibilityNodeInfo): String {
        val row = sw.parent?.parent ?: sw.parent ?: sw
        return (collectSubtreeText(row) + " " + collectSubtreeText(sw)).lowercase()
    }

    private fun findSwitchInPanel(root: AccessibilityNodeInfo, target: String): AccessibilityNodeInfo? {
        val switches = mutableListOf<AccessibilityNodeInfo>()
        collectCheckableNodes(root, switches)
        for (sw in switches) {
            val rowText = getSwitchRowText(sw)
            val matched = when (target) {
                "wifi" -> Regex("\\bwi-?fi\\b").containsMatchIn(rowText)
                "mobile_data" -> {
                    val isWifiRow = Regex("\\bwi-?fi\\b").containsMatchIn(rowText)
                    !isWifiRow && (
                        rowText.contains("mobile data") ||
                            rowText.contains("cellular") ||
                            rowText.contains("mobile network") ||
                            Regex("\\b(5g|4g|lte|sim\\s*[12]?)\\b").containsMatchIn(rowText)
                        )
                }
                "bluetooth" -> rowText.contains("bluetooth")
                else -> rowText.contains(target.replace("_", " "))
            }
            if (matched) return sw
        }
        return null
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            node.stateDescription?.let { sb.append(it).append(' ') }
        }
        for (i in 0 until node.childCount) {
            sb.append(collectSubtreeText(node.getChild(i)))
        }
        return sb.toString()
    }

    private fun readNodeCheckedState(node: AccessibilityNodeInfo): Boolean? {
        if (node.isCheckable) return node.isChecked
        val stateText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            node.stateDescription?.toString()?.lowercase()?.trim() ?: ""
        } else {
            ""
        }
        val combined = "$stateText ${collectSubtreeText(node).lowercase()}"
        if (stateText == "on" || stateText == "enabled" || stateText == "connected" ||
            Regex("\\b(enabled|connected)\\b").containsMatchIn(stateText)
        ) return true
        if (stateText == "off" || stateText == "disabled" || stateText == "not connected" ||
            Regex("\\b(disabled|disconnected)\\b").containsMatchIn(stateText)
        ) return false

        val hasOnWord = Regex("\\b(on|enabled|connected)\\b").containsMatchIn(combined)
        val hasOffWord = Regex("\\b(off|disabled|not connected|disconnected)\\b").containsMatchIn(combined)
        return when {
            hasOnWord && !hasOffWord -> true
            hasOffWord && !hasOnWord -> false
            else -> null
        }
    }

    private fun findTargetTile(roots: List<AccessibilityNodeInfo>, target: String): AccessibilityNodeInfo? {
        val keywords = when (target) {
            "internet" -> listOf("internet")
            "wifi" -> listOf("wi-fi", "wifi")
            "bluetooth" -> listOf("bluetooth")
            "mobile_data" -> listOf("mobile data", "cellular", "mobile network")
            "location" -> listOf("location", "gps")
            "airplane_mode" -> listOf("airplane mode", "flight mode", "aeroplane mode")
            "hotspot" -> listOf("hotspot", "tethering", "mobile hotspot")
            "nfc" -> listOf("nfc")
            else -> listOf(target.replace("_", " "))
        }
        for (root in roots) {
            val found = findMatchingTileNode(root, keywords)
            if (found != null) return found
        }
        return null
    }

    private fun findMatchingTileNode(
        node: AccessibilityNodeInfo,
        keywords: List<String>
    ): AccessibilityNodeInfo? {
        val desc = (node.contentDescription?.toString() ?: "").lowercase()
        val text = (node.text?.toString() ?: "").lowercase()
        val matched = keywords.any { kw ->
            val pattern = Regex("\\b${Regex.escape(kw)}\\b")
            pattern.containsMatchIn(desc) || pattern.containsMatchIn(text)
        }
        if (matched && node.isVisibleToUser) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findMatchingTileNode(child, keywords)
            if (found != null) return found
        }
        return null
    }

    private fun findClickableTextNode(
        node: AccessibilityNodeInfo,
        exactKeywords: List<String>
    ): AccessibilityNodeInfo? {
        val text = (node.text?.toString() ?: "").lowercase().trim()
        val desc = (node.contentDescription?.toString() ?: "").lowercase().trim()
        if (node.isVisibleToUser && exactKeywords.any { kw -> text == kw || desc == kw }) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findClickableTextNode(child, exactKeywords)
            if (found != null) return found
        }
        return null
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
            val stroke = GestureDescription.StrokeDescription(path, 0, 30)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(gesture, null, null)
            if (dispatched) return
        }
        targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }
}
