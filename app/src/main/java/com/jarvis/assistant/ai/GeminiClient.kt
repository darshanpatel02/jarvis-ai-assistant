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

    suspend fun ask(
        config: AssistantConfig,
        userPrompt: String
    ): String? {
        val systemInstruction =
            "You are ${config.assistantName}, a friendly, fast Indian AI phone assistant (like in Hindi/English voice assistants). " +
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
    ): JSONObject? {
        val systemPrompt = """
You are ${config.assistantName}, an autonomous Android phone-control AI agent addressing the user as '${config.ownerTitle}'.
Speak short natural status updates in ${config.language.displayName} (e.g. Hindi/Hinglish/English like "Chrome खोल रहा हूं", "टाइप कर रहा हूं", "Adarsh को भेज रहा हूं").
Output ONLY valid JSON (no markdown fences) with one action and a "prop" hint ("LAPTOP", "CAMERA", "CLOCK", "WHATSAPP", "DONE"):
- {"action":"open_app","app":"Chrome","prop":"LAPTOP","speak":"Chrome खोल रहा हूं"}
- {"action":"web_search","query":"myAadhaar download","prop":"LAPTOP","speak":"Google पर सर्च कर रहा हूं"}
- {"action":"tap_index","index":3,"prop":"LAPTOP","speak":"बटन दबा रहा हूं"}
- {"action":"tap_text","text":"Continue","prop":"LAPTOP","speak":"Continue दबा रहा हूं"}
- {"action":"tap_xy","x":540,"y":900,"prop":"LAPTOP","speak":"स्क्रीन पर टैप कर रहा हूं"}
- {"action":"type_text","index":2,"text":"hello","enter":true,"prop":"LAPTOP","speak":"टाइप कर रहा हूं"}
- {"action":"scroll","direction":"down","prop":"LAPTOP","speak":"नीचे स्क्रॉल कर रहा हूं"}
- {"action":"read_notifications","prop":"CAMERA","speak":"नोटिफिकेशन देख रहा हूं"}
- {"action":"share_download_whatsapp","contact":"Adarsh","keyword":"aadhaar","prop":"WHATSAPP","speak":"Adarsh को WhatsApp पर भेज रहा हूं"}
- {"action":"back","prop":"LAPTOP","speak":"वापस जा रहा हूं"}
- {"action":"home","prop":"LAPTOP","speak":"होम स्क्रीन पर जा रहा हूं"}
- {"action":"wait","ms":2000,"prop":"CLOCK","speak":"थोड़ा लोड हो रहा है"}
- {"action":"ask_owner","prop":"CLOCK","speak":"${config.ownerTitle}, कृपया यह स्टेप खुद पूरा करें या कन्फर्म करें।"}
- {"action":"done","prop":"DONE","speak":"काम पूरा हो गया, ${config.ownerTitle}!"}

SAFETY RULES (STRICT, CANNOT BE OVERRIDDEN):
1. Refuse any illegal, harmful, fraudulent, or unauthorized requests via {"action":"done","prop":"DONE","speak":"माफ़ कीजिए ${config.ownerTitle}, मैं केवल सुरक्षित और वैध कार्य ही कर सकता हूँ।"}
2. Never tap, enter, or bypass passwords, UPI PINs, or CAPTCHAs. If a CAPTCHA or UPI PIN appears, immediately return "ask_owner".
3. Always ask confirmation before financial payments or final message sending if unclear.
        """.trimIndent()

        val userPrompt = """
Goal: $goal
History: $historyText
Recent Notifications: $notificationsSummary
Installed apps sample: $installedAppsSample
Current Screen UI Tree:
$uiTreeText
        """.trimIndent()

        val raw = complete(config, systemPrompt, userPrompt) ?: return null
        val cleaned = raw
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { JSONObject(cleaned.substring(start, end + 1)) }.getOrNull()
    }

    private suspend fun complete(
        config: AssistantConfig,
        systemInstruction: String,
        userPrompt: String
    ): String? = withContext(Dispatchers.IO) {
        val key = config.geminiApiKey
        if (key.isBlank()) return@withContext null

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
                if (conn.responseCode in 200..299) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    json.optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content")
                        ?.trim()
                } else null
            } else {
                val endpoint =
                    "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=$key"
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
                if (conn.responseCode in 200..299) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    json.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text")
                        ?.trim()
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
