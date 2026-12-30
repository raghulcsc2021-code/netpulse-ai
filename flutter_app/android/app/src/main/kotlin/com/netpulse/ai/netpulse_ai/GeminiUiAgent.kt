package com.netpulse.ai.netpulse_ai

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object GeminiUiAgent {
    private const val KEY_API_KEY = "gemini_api_key"
    private const val KEY_AGENT_ENABLED = "gemini_ui_agent_enabled"
    private const val KEY_MODEL = "gemini_model"
    private val executor = Executors.newSingleThreadExecutor()

    fun saveConfig(context: Context, apiKey: String, enabled: Boolean, model: String = "gemini-2.5-flash") {
        context.getSharedPreferences(RadioController.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_API_KEY, apiKey.trim())
            .putBoolean(KEY_AGENT_ENABLED, enabled)
            .putString(KEY_MODEL, model.trim().ifEmpty { "gemini-2.5-flash" })
            .apply()
    }

    fun getModel(context: Context): String {
        return context.getSharedPreferences(RadioController.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MODEL, "gemini-2.5-flash")
            ?.trim()
            ?.ifEmpty { "gemini-2.5-flash" } ?: "gemini-2.5-flash"
    }

    fun getApiKey(context: Context): String {
        return context.getSharedPreferences(RadioController.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_API_KEY, "")
            ?.trim() ?: ""
    }

    fun isEnabled(context: Context): Boolean {
        return context.getSharedPreferences(RadioController.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AGENT_ENABLED, true) && getApiKey(context).isNotEmpty()
    }

    data class NodeEntry(
        val index: Int,
        val node: AccessibilityNodeInfo,
        val text: String,
        val desc: String,
        val checked: Boolean,
        val checkable: Boolean
    )

    fun decideClickAsync(
        context: Context,
        root: AccessibilityNodeInfo,
        targets: List<String>,
        turnOn: Boolean,
        callback: (AccessibilityNodeInfo?) -> Unit
    ) {
        val apiKey = getApiKey(context)
        if (apiKey.isEmpty()) {
            callback(null)
            return
        }

        val entries = mutableListOf<NodeEntry>()
        collectInteractiveNodes(root, entries)
        if (entries.isEmpty()) {
            callback(null)
            return
        }

        val nodesJson = JSONArray()
        for (e in entries.take(45)) {
            nodesJson.put(
                JSONObject().apply {
                    put("index", e.index)
                    put("text", e.text)
                    put("desc", e.desc)
                    put("checked", e.checked)
                    put("checkable", e.checkable)
                }
            )
        }

        val actionWord = if (turnOn) "ON" else "OFF"
        val prompt = """
You are an Android UI automation agent inside Quick Settings / Settings.
Goal: Turn $actionWord these targets: ${targets.joinToString(", ")}.
Interactive UI nodes JSON:
$nodesJson

Pick ONE node index to click next to turn $actionWord one of the remaining targets (or click "Done" if a sub-panel like Internet/Bluetooth is open and targets are already $actionWord).
Return strict JSON only: {"click_index": <int or -1 if nothing to click>, "reason": "<short string>"}
""".trim()

        executor.execute {
            var chosen: AccessibilityNodeInfo? = null
            val modelsToTry = listOf(getModel(context), "gemini-2.5-flash", "gemini-2.0-flash").distinct()
            for (modelId in modelsToTry) {
                try {
                    val url = URL(
                        "https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent?key=$apiKey"
                    )
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5000
                    readTimeout = 7000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }

                val body = JSONObject().apply {
                    put(
                        "contents",
                        JSONArray().put(
                            JSONObject().put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", prompt))
                            )
                        )
                    )
                    put(
                        "generationConfig",
                        JSONObject().put("responseMimeType", "application/json")
                    )
                }

                OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }

                if (conn.responseCode in 200..299) {
                    val responseText = BufferedReader(InputStreamReader(conn.inputStream)).use {
                        it.readText()
                    }
                    val respJson = JSONObject(responseText)
                    val rawText = respJson
                        .getJSONArray("candidates")
                        .getJSONObject(0)
                        .getJSONObject("content")
                        .getJSONArray("parts")
                        .getJSONObject(0)
                        .getString("text")
                    val decision = JSONObject(rawText)
                    val clickIdx = decision.optInt("click_index", -1)
                    if (clickIdx in entries.indices) {
                        chosen = entries[clickIdx].node
                    }
                    conn.disconnect()
                    break
                }
                val code = conn.responseCode
                conn.disconnect()
                if (code != 404) break
            } catch (_: Exception) {
            }
            }
            callback(chosen)
        }
    }

    private fun collectInteractiveNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<NodeEntry>
    ) {
        if (out.size >= 45) return
        val text = node.text?.toString()?.trim() ?: ""
        val desc = node.contentDescription?.toString()?.trim() ?: ""
        val state = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            node.stateDescription?.toString()?.trim() ?: ""
        } else {
            ""
        }
        val combinedDesc = listOf(desc, state).filter { it.isNotEmpty() }.joinToString(" | ")
        if ((node.isClickable || node.isCheckable) && (text.isNotEmpty() || combinedDesc.isNotEmpty())) {
            out.add(
                NodeEntry(
                    index = out.size,
                    node = node,
                    text = text,
                    desc = combinedDesc,
                    checked = node.isChecked,
                    checkable = node.isCheckable
                )
            )
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectInteractiveNodes(child, out)
        }
    }
}
