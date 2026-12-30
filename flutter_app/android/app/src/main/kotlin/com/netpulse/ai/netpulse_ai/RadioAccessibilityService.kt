package com.netpulse.ai.netpulse_ai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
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

    // Event-driven Direct Settings Panel state (zero-delay hardware switching)
    private var activeDirectTarget: String? = null
    private var activeDirectTurnOn: Boolean = false
    private var activeDirectClicked: Boolean = false
    private var activeDirectCallback: ((Boolean) -> Unit)? = null
    private var activeDirectTimeout: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        onServiceConnectionChanged?.invoke(true)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        clearDirectWait()
        onServiceConnectionChanged?.invoke(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        clearDirectWait()
        onServiceConnectionChanged?.invoke(false)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return

        // Zero-delay event-driven click when our Direct Settings Panel/Activity appears
        val directTarget = activeDirectTarget
        if (directTarget != null && !activeDirectClicked &&
            (pkg == "com.android.settings" || pkg == "com.android.systemui")
        ) {
            handler.post { tryClickActiveDirectTarget() }
        }

        if (pkg == "com.android.systemui" || pkg == "com.android.settings") {
            val now = System.currentTimeMillis()
            if (now - lastEventHintMs > 300L) {
                lastEventHintMs = now
                onSystemUiStateHint?.invoke()
            }
        }
    }

    override fun onInterrupt() {
        clearDirectWait()
        pendingBatches.clear()
        isProcessing = false
        onAutomationEvent?.invoke("idle", "Automation interrupted", emptyMap())
    }

    private fun clearDirectWait() {
        activeDirectTimeout?.let { handler.removeCallbacks(it) }
        activeDirectTimeout = null
        activeDirectTarget = null
        activeDirectClicked = false
        activeDirectCallback = null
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
            for (w in winList) {
                val r = w.root ?: continue
                val pkg = r.packageName?.toString() ?: ""
                if (pkg == "com.android.systemui" || pkg == "com.android.settings") {
                    roots.add(r)
                }
            }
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
        }, 70L)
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
        }, 90L)
    }

    private fun processNextBatch() {
        if (pendingBatches.isEmpty()) {
            isProcessing = false
            return
        }
        isProcessing = true
        val batch = pendingBatches.removeAt(0)
        val batchResults = mutableMapOf<String, String>()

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

        // Separate Direct Settings targets (wifi, bluetooth, mobile_data) from QS-only tiles (location, nfc, etc.)
        val directTargets = needed.filter {
            it.first == "wifi" || it.first == "bluetooth" || it.first == "mobile_data"
        }
        val simpleTargets = needed.filter {
            it.first != "wifi" && it.first != "bluetooth" && it.first != "mobile_data"
        }

        // Fast path: if only Wi-Fi / Bluetooth / Mobile Data are needed, go STRAIGHT to zero-delay Direct Settings Panel!
        if (simpleTargets.isEmpty()) {
            runDirectSettingsSequence(directTargets, 0, batchResults) {
                returnToAppAndFinish(batchResults, batch.onComplete)
            }
            return
        }

        // Otherwise handle QS-only tiles first, then execute guaranteed zero-delay Direct Settings Panel for Wi-Fi / BT / Data
        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        waitForSystemUiReady(0, 12) {
            processSimpleTilesSequentially(simpleTargets, 0, batchResults, allowSwipeForMissing = true) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                }
                handler.postDelayed({
                    runDirectSettingsSequence(directTargets, 0, batchResults) {
                        returnToAppAndFinish(batchResults, batch.onComplete)
                    }
                }, 120L)
            }
        }
    }

    /**
     * NEW ZERO-DELAY DIRECT SETTINGS PANEL METHOD:
     * Launches the exact Android Settings Panel / Activity for Wi-Fi, Bluetooth, or Mobile Data
     * with NO_ANIMATION, waits for onAccessibilityEvent (0ms polling latency), flips the master
     * switch via ACTION_CLICK (instant), confirms real hardware state, and closes straight back.
     */
    private fun runDirectSettingsSequence(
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
            runDirectSettingsSequence(targets, index + 1, batchResults, onComplete)
            return
        }

        val intent = buildDirectSettingsIntent(target)
        if (intent == null) {
            batchResults[target] = "unsupported_direct_panel"
            runDirectSettingsSequence(targets, index + 1, batchResults, onComplete)
            return
        }

        onAutomationEvent?.invoke(
            "running",
            "Direct switching ${target.replace("_", " ").uppercase()} ${if (turnOn) "ON" else "OFF"}...",
            batchResults
        )

        clearDirectWait()
        activeDirectTarget = target
        activeDirectTurnOn = turnOn
        activeDirectClicked = false
        activeDirectCallback = { matched ->
            batchResults[target] = if (matched) "toggled_direct_settings" else "toggle_unverified"
            // Close the Settings panel/activity immediately
            val activePkg = rootInActiveWindow?.packageName?.toString()
            if (activePkg == "com.android.settings" || activePkg == "com.android.systemui") {
                performGlobalAction(GLOBAL_ACTION_BACK)
            }
            handler.postDelayed({
                runDirectSettingsSequence(targets, index + 1, batchResults, onComplete)
            }, 180L)
        }

        val timeoutRunnable = Runnable {
            val cb = activeDirectCallback
            clearDirectWait()
            val matched = isTargetAlreadyDesired(target, turnOn)
            cb?.invoke(matched)
        }
        activeDirectTimeout = timeoutRunnable
        handler.postDelayed(timeoutRunnable, 2200L)

        try {
            intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
            startActivity(intent)
        } catch (_: Exception) {
            val cb = activeDirectCallback
            clearDirectWait()
            cb?.invoke(false)
        }
    }

    private fun buildDirectSettingsIntent(target: String): Intent? {
        return when (target) {
            "wifi" -> Intent(Settings.ACTION_WIFI_SETTINGS)
            "mobile_data" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            } else {
                Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
            }
            "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            else -> null
        }
    }

    private fun tryClickActiveDirectTarget() {
        val target = activeDirectTarget ?: return
        val turnOn = activeDirectTurnOn
        if (activeDirectClicked) return

        // If hardware is already in the desired state, finish immediately!
        if (isTargetAlreadyDesired(target, turnOn)) {
            val cb = activeDirectCallback
            clearDirectWait()
            cb?.invoke(true)
            return
        }

        val roots = getSystemUiRoots()
        val sw = findBestMasterSwitch(roots, target) ?: return

        activeDirectClicked = true
        val swState = readNodeCheckedState(sw)
        if (swState == null || swState != turnOn) {
            val clicked = performInstantClick(sw)
            if (!clicked) {
                pressTileWithTouch(sw)
            }
        }

        // Verify hardware state quickly; if ACTION_CLICK didn't toggle, retry with touch gesture
        waitForHardwareState(target, turnOn, 0, 4) { matched ->
            if (matched) {
                val cb = activeDirectCallback
                clearDirectWait()
                cb?.invoke(true)
            } else {
                val retrySw = findBestMasterSwitch(getSystemUiRoots(), target)
                if (retrySw != null && !isTargetAlreadyDesired(target, turnOn)) {
                    pressTileWithTouch(retrySw)
                }
                waitForHardwareState(target, turnOn, 0, 6) { retryMatched ->
                    if (retryMatched) {
                        val cb = activeDirectCallback
                        clearDirectWait()
                        cb?.invoke(true)
                    } else {
                        val confirmed = tryConfirmDialog(turnOn)
                        if (confirmed) {
                            waitForHardwareState(target, turnOn, 0, 6) { cMatch ->
                                val cb = activeDirectCallback
                                clearDirectWait()
                                cb?.invoke(cMatch)
                            }
                        } else {
                            val cb = activeDirectCallback
                            clearDirectWait()
                            cb?.invoke(isTargetAlreadyDesired(target, turnOn))
                        }
                    }
                }
            }
        }
    }

    private fun findBestMasterSwitch(
        roots: List<AccessibilityNodeInfo>,
        target: String
    ): AccessibilityNodeInfo? {
        // 1. Exact keyword row match across Settings / SystemUI windows
        for (root in roots) {
            val match = findSwitchInPanel(root, target)
            if (match != null) return match
        }
        // 2. Fallback for dedicated single-radio Settings screens (Bluetooth / Wi-Fi):
        // the first visible checkable switch at the top is the master toggle.
        if (target == "bluetooth" || target == "wifi") {
            for (root in roots) {
                val switches = mutableListOf<AccessibilityNodeInfo>()
                collectCheckableNodes(root, switches)
                val firstVisible = switches.firstOrNull { it.isVisibleToUser && it.isEnabled }
                if (firstVisible != null) return firstVisible
            }
        }
        return null
    }

    private fun performInstantClick(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        var p: AccessibilityNodeInfo? = node.parent
        var depth = 0
        while (p != null && depth < 4) {
            if (p.isClickable && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            p = p.parent
            depth++
        }
        return false
    }

    private fun returnToAppAndFinish(
        batchResults: Map<String, String>,
        onComplete: ((Map<String, String>) -> Unit)?
    ) {
        handler.postDelayed({
            try {
                val launch = packageManager.getLaunchIntentForPackage(packageName)
                if (launch != null) {
                    launch.addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                    startActivity(launch)
                }
            } catch (_: Exception) {
            }
            onAutomationEvent?.invoke("completed", "Automation finished", batchResults)
            onComplete?.invoke(batchResults)
            isProcessing = false
            if (pendingBatches.isNotEmpty()) {
                handler.post { processNextBatch() }
            }
        }, 80L)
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
                moveTo(w * 0.50f, h * 0.16f)
                lineTo(w * 0.50f, h * 0.55f)
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 200)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(gesture, null, null)
        if (!ok) {
            onDone()
            return
        }
        handler.postDelayed(onDone, 320L)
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

        if (isTargetAlreadyDesired(target, turnOn)) {
            batchResults[target] = if (turnOn) "already_on" else "already_off"
            processSimpleTilesSequentially(targets, index + 1, batchResults, allowSwipeForMissing, onComplete)
            return
        }

        val roots = getSystemUiRoots()
        val tile = findTargetTile(roots, target)

        if (tile == null) {
            if (allowSwipeForMissing) {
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

        if (hw == null) {
            val nodeState = readNodeCheckedState(tile)
            if (nodeState != null && nodeState == turnOn) {
                batchResults[target] = if (turnOn) "already_on" else "already_off"
                onDone()
                return
            }
            if (nodeState == null && !turnOn) {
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
                if (!performInstantClick(btn)) {
                    pressTileWithTouch(btn)
                }
                return true
            }
        }
        return false
    }

    private fun getSwitchRowText(sw: AccessibilityNodeInfo): String {
        val row = sw.parent?.parent ?: sw.parent ?: sw
        return (collectSubtreeText(row) + " " + collectSubtreeText(sw)).lowercase()
    }

    private fun findSwitchInPanel(root: AccessibilityNodeInfo, target: String): AccessibilityNodeInfo? {
        val switches = mutableListOf<AccessibilityNodeInfo>()
        collectCheckableNodes(root, switches)
        for (sw in switches) {
            if (!sw.isVisibleToUser) continue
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
            val stroke = GestureDescription.StrokeDescription(path, 0, 25)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(gesture, null, null)
            if (dispatched) return
        }
        targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }
}
