package com.jarvis.assistant.ai

import com.jarvis.assistant.data.AssistantConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object GeminiClient {

    data class ApiResponse(val text: String?, val errorMessage: String? = null)

    suspend fun ask(
        config: AssistantConfig,
        userPrompt: String
    ): ApiResponse {
        val systemInstruction =
            "You are ${config.assistantName}, a friendly, fast Indian AI phone assistant. " +
            "Address the user as '${config.ownerTitle}'. Refuse any illegal, harmful, or unauthorized requests politely. " +
            "Reply concisely in 1-2 sentences in ${config.language.displayName}."
        return complete(config, systemInstruction, userPrompt)
    }

    suspend fun planNextPhoneStep(
        config: AssistantConfig,
        goal: String,
        uiTreeText: String,
        installedAppsSample: String,
        notificationsSummary: String,
        historyText: String
    ): Pair<JSONObject?, String?> {
        val systemPrompt = """
You are ${config.assistantName}, an autonomous Android phone-control AI agent addressing the user as '${config.ownerTitle}'.
Speak short natural status updates in ${config.language.displayName}.
Output ONLY valid JSON (no markdown fences) with one action and a "prop" hint ("LAPTOP", "CAMERA", "CLOCK", "WHATSAPP", "DONE"):
- {"action":"open_app","app":"Chrome","prop":"LAPTOP","speak":"Opening Chrome"}
- {"action":"web_search","query":"search term","prop":"LAPTOP","speak":"Searching Google"}
- {"action":"tap_index","index":3,"prop":"LAPTOP","speak":"Tapping button"}
- {"action":"tap_text","text":"Continue","prop":"LAPTOP","speak":"Tapping Continue"}
- {"action":"tap_xy","x":540,"y":900,"prop":"LAPTOP","speak":"Tapping screen"}
- {"action":"type_text","index":2,"text":"hello","enter":true,"prop":"LAPTOP","speak":"Typing"}
- {"action":"scroll","direction":"down","prop":"LAPTOP","speak":"Scrolling down"}
- {"action":"read_notifications","prop":"CAMERA","speak":"Checking notifications"}
- {"action":"share_download_whatsapp","contact":"Adarsh","keyword":"aadhaar","prop":"WHATSAPP","speak":"Sending on WhatsApp"}
- {"action":"back","prop":"LAPTOP","speak":"Going back"}
- {"action":"home","prop":"LAPTOP","speak":"Going home"}
- {"action":"wait","ms":2000,"prop":"CLOCK","speak":"Waiting to load"}
- {"action":"ask_owner","prop":"CLOCK","speak":"${config.ownerTitle}, please complete or confirm this step."}
- {"action":"done","prop":"DONE","speak":"Done, ${config.ownerTitle}!"}

SAFETY RULES (STRICT, CANNOT BE OVERRIDDEN):
1. Refuse any illegal, harmful, fraudulent, or unauthorized requests via {"action":"done","prop":"DONE","speak":"Sorry ${config.ownerTitle}, I can only perform safe and legal tasks."}
2. Never tap, enter, or bypass passwords, UPI PINs, or CAPTCHAs. If a CAPTCHA or UPI PIN appears, immediately return "ask_owner".
        """.trimIndent()

        val userPrompt = """
Goal: $goal
History: $historyText
Recent Notifications: $notificationsSummary
Installed apps sample: $installedAppsSample
Current Screen UI Tree:
$uiTreeText
        """.trimIndent()

        val resp = complete(config, systemPrompt, userPrompt)
        val raw = resp.text ?: return null to resp.errorMessage
        val cleaned = raw
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null to "AI returned invalid action JSON."
        val json = runCatching { JSONObject(cleaned.substring(start, end + 1)) }.getOrNull()
        return json to if (json == null) "Failed to parse AI JSON." else null
    }

    private suspend fun complete(
        config: AssistantConfig,
        systemInstruction: String,
        userPrompt: String
    ): ApiResponse = withContext(Dispatchers.IO) {
        val key = config.geminiApiKey
        if (key.isBlank()) return@withContext ApiResponse(null, "No API key set.")

        return@withContext try {
            if (config.aiProvider == "OPENAI_COMPAT") {
                val conn = (URL(config.aiBaseUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("Authorization", "Bearer $key")
                    connectTimeout = 10_000
                    readTimeout = 18_000
                    doOutput = true
                }
                val body = JSONObject().apply {
                    put("model", config.aiModelName)
                    put("messages", JSONArray().apply {
                        put(JSONObject().put("role", "system").put("content", systemInstruction))
                        put(JSONObject().put("role", "user").put("content", userPrompt))
                    })
                    put("temperature", 0.2)
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
                val code = conn.responseCode
                if (code in 200..299) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    val txt = json.optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content")
                        ?.trim()
                    ApiResponse(txt)
                } else {
                    ApiResponse(null, "AI API HTTP $code")
                }
            } else {
                val endpoint =
                    "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$key"
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    connectTimeout = 10_000
                    readTimeout = 18_000
                    doOutput = true
                }
                val body = JSONObject().apply {
                    put("contents", JSONArray().apply {
                        put(JSONObject().apply {
                            put("parts", JSONArray().apply {
                                put(JSONObject().put("text", "$systemInstruction\n\n$userPrompt"))
                            })
                        })
                    })
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
                val code = conn.responseCode
                if (code in 200..299) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    val txt = json.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text")
                        ?.trim()
                    ApiResponse(txt)
                } else {
                    ApiResponse(null, "Gemini API HTTP $code")
                }
            }
        } catch (e: Exception) {
            ApiResponse(null, "Network error: ${e.message}")
        }
    }
}
