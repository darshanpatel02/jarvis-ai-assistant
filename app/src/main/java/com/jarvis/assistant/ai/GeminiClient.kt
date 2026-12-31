package com.jarvis.assistant.ai

import com.jarvis.assistant.data.AssistantConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object GeminiClient {

    data class ApiResponse(val text: String?, val errorMessage: String? = null)

    @Volatile
    private var discoveredGeminiModel: String? = null

    suspend fun ask(
        config: AssistantConfig,
        userPrompt: String,
        screenshotJpegBase64: String? = null
    ): ApiResponse {
        val vault = config.formatPersonalVaultSummary()
        val history = config.getConversationHistory().takeLast(6)
            .joinToString("\n") { "${it.role}: ${it.text}" }
        val systemInstruction =
            "You are ${config.assistantName}, a world-class personal AI phone assistant combining Siri AI + Jarvis intelligence. " +
            "Address the user as '${config.ownerTitle}'. Personal memory facts: [$vault]. " +
            "Recent conversation:\n$history\n" +
            "Refuse any illegal, harmful, or unauthorized requests politely. Reply concisely in 1-3 sentences in ${config.language.displayName}."
        return complete(config, systemInstruction, userPrompt, screenshotJpegBase64)
    }

    suspend fun planNextPhoneStep(
        config: AssistantConfig,
        goal: String,
        uiTreeText: String,
        installedAppsSample: String,
        notificationsSummary: String,
        personalVaultSummary: String,
        historyText: String,
        screenshotJpegBase64: String?
    ): Pair<JSONObject?, String?> {
        val systemPrompt = """
You are ${config.assistantName}, an elite autonomous Android phone-control AI agent addressing '${config.ownerTitle}'.
You receive BOTH the current screen screenshot (when available) AND the UI tree.
Think carefully, recover automatically if any step failed or a page shows an error/slow load, and execute the full multi-step task end-to-end!
Speak short natural updates in ${config.language.displayName}.

Output ONLY valid JSON (no markdown fences) with one action and "prop" ("LAPTOP", "CAMERA", "CLOCK", "WHATSAPP", "DONE"):
- {"action":"open_app","app":"Chrome","prop":"LAPTOP","speak":"Opening Chrome"}
- {"action":"open_url","url":"https://myaadhaar.uidai.gov.in/","prop":"LAPTOP","speak":"Opening website"}
- {"action":"web_search","query":"search term","prop":"LAPTOP","speak":"Searching Google"}
- {"action":"scan_album_and_docs","keyword":"aadhaar","prop":"CAMERA","speak":"Scanning your album and documents"}
- {"action":"save_memory","key":"aadhaar","value":"123456789012","prop":"LAPTOP","speak":"Saved to memory"}
- {"action":"copy_and_paste_otp","index":3,"prop":"LAPTOP","speak":"Pasting OTP from notification"}
- {"action":"tap_index","index":3,"prop":"LAPTOP","speak":"Tapping button"}
- {"action":"tap_text","text":"Send OTP","prop":"LAPTOP","speak":"Tapping Send OTP"}
- {"action":"tap_xy","x":500,"y":650,"prop":"LAPTOP","speak":"Tapping screen"}  (x,y are normalized 0..1000 screen coordinates!)
- {"action":"type_text","index":2,"text":"value","enter":true,"prop":"LAPTOP","speak":"Entering value"}
- {"action":"scroll","direction":"down","prop":"LAPTOP","speak":"Scrolling down"}
- {"action":"read_notifications","prop":"CAMERA","speak":"Checking notifications"}
- {"action":"share_download_whatsapp","contact":"Adarsh","keyword":"aadhaar","prop":"WHATSAPP","speak":"Sending on WhatsApp"}
- {"action":"back","prop":"LAPTOP","speak":"Going back"}
- {"action":"home","prop":"LAPTOP","speak":"Going home"}
- {"action":"wait","ms":2500,"prop":"CLOCK","speak":"Waiting for page to load"}
- {"action":"ask_owner","prop":"CLOCK","speak":"${config.ownerTitle}, please solve the CAPTCHA or enter PIN on screen, then say continue."}
- {"action":"done","prop":"DONE","speak":"Task completed, ${config.ownerTitle}!"}

SELF-HEALING & SAFETY RULES:
1. If a website fails to load, tap Reload or try web_search. If a tap missed, use tap_xy from the screenshot (0..1000).
2. If you need personal numbers/IDs like Aadhaar or PAN, call scan_album_and_docs first!
3. If an OTP field is visible and notifications show a recent OTP, call copy_and_paste_otp!
4. NEVER read, compute, or enter a CAPTCHA or banking/UPI PIN! If any CAPTCHA or UPI PIN appears, immediately return ask_owner.
5. Refuse illegal/harmful tasks via {"action":"done","prop":"DONE","speak":"Sorry ${config.ownerTitle}, I can only perform safe and legal tasks."}
        """.trimIndent()

        val userPrompt = """
Goal: $goal
Personal Memory Vault: $personalVaultSummary
Step History: $historyText
Recent Notifications: $notificationsSummary
Installed Apps: $installedAppsSample
Current Screen UI Tree:
$uiTreeText
        """.trimIndent()

        val resp = complete(config, systemPrompt, userPrompt, screenshotJpegBase64)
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
        userPrompt: String,
        screenshotJpegBase64: String?
    ): ApiResponse = withContext(Dispatchers.IO) {
        val rawKey = config.geminiApiKey.trim().trim('"', '\'')
        if (rawKey.isBlank()) return@withContext ApiResponse(null, "No API key set.")

        val useOpenAiCompat = config.aiProvider == "OPENAI_COMPAT" ||
            rawKey.startsWith("gsk_") ||
            rawKey.startsWith("sk-")

        return@withContext try {
            if (useOpenAiCompat) {
                val (url, model) = when {
                    rawKey.startsWith("gsk_") ->
                        "https://api.groq.com/openai/v1/chat/completions" to
                            if (screenshotJpegBase64 != null) "meta-llama/llama-4-scout-17b-16e-instruct" else "llama-3.3-70b-versatile"
                    rawKey.startsWith("sk-or-") ->
                        "https://openrouter.ai/api/v1/chat/completions" to "google/gemini-2.0-flash-001"
                    config.aiProvider == "OPENAI_COMPAT" ->
                        config.aiBaseUrl to config.aiModelName
                    else ->
                        "https://api.openai.com/v1/chat/completions" to "gpt-4o-mini"
                }
                callOpenAiCompat(url, model, rawKey, systemInstruction, userPrompt, screenshotJpegBase64)
            } else {
                callGeminiWithFallback(rawKey, systemInstruction, userPrompt, screenshotJpegBase64)
            }
        } catch (e: Exception) {
            ApiResponse(null, "Network error: ${e.message}")
        }
    }

    private fun callOpenAiCompat(
        endpoint: String,
        model: String,
        key: String,
        systemInstruction: String,
        userPrompt: String,
        screenshotJpegBase64: String?
    ): ApiResponse {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Authorization", "Bearer $key")
            connectTimeout = 12_000
            readTimeout = 22_000
            doOutput = true
        }
        val userContent: Any = if (screenshotJpegBase64 != null) {
            JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", userPrompt))
                put(JSONObject().put("type", "image_url").put(
                    "image_url",
                    JSONObject().put("url", "data:image/jpeg;base64,$screenshotJpegBase64")
                ))
            }
        } else userPrompt

        val body = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemInstruction))
                put(JSONObject().put("role", "user").put("content", userContent))
            })
            put("temperature", 0.2)
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
        val code = conn.responseCode
        return if (code in 200..299) {
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val txt = json.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                ?.trim()
            ApiResponse(txt)
        } else {
            val errDetail = runCatching { conn.errorStream?.bufferedReader()?.readText()?.take(160) }.getOrNull()
            ApiResponse(null, "AI API HTTP $code${if (!errDetail.isNullOrBlank()) ": $errDetail" else ""}")
        }
    }

    private fun callGeminiWithFallback(
        key: String,
        systemInstruction: String,
        userPrompt: String,
        screenshotJpegBase64: String?
    ): ApiResponse {
        val encodedKey = URLEncoder.encode(key, "UTF-8")
        val candidates = linkedSetOf<String>()
        discoveredGeminiModel?.let { candidates.add(it) }
        candidates.addAll(
            listOf(
                "gemini-2.5-flash",
                "gemini-2.0-flash",
                "gemini-flash-latest",
                "gemini-2.5-flash-lite",
                "gemini-1.5-flash-latest",
                "gemini-1.5-flash"
            )
        )

        var lastErr = "HTTP 404"
        for (model in candidates) {
            val resp = callSingleGeminiModel(model, encodedKey, systemInstruction, userPrompt, screenshotJpegBase64)
            if (resp.text != null) {
                discoveredGeminiModel = model
                return resp
            }
            lastErr = resp.errorMessage ?: "error"
            if (!lastErr.contains("404")) {
                return resp
            }
        }

        val discovered = discoverAvailableGeminiModel(encodedKey)
        if (discovered != null) {
            val resp = callSingleGeminiModel(discovered, encodedKey, systemInstruction, userPrompt, screenshotJpegBase64)
            if (resp.text != null) {
                discoveredGeminiModel = discovered
                return resp
            }
            return resp
        }
        return ApiResponse(null, lastErr)
    }

    private fun callSingleGeminiModel(
        model: String,
        encodedKey: String,
        systemInstruction: String,
        userPrompt: String,
        screenshotJpegBase64: String?
    ): ApiResponse {
        val cleanModel = model.removePrefix("models/")
        val endpoint =
            "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent?key=$encodedKey"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connectTimeout = 12_000
            readTimeout = 22_000
            doOutput = true
        }
        val parts = JSONArray().apply {
            put(JSONObject().put("text", "$systemInstruction\n\n$userPrompt"))
            if (screenshotJpegBase64 != null) {
                put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject().apply {
                            put("mimeType", "image/jpeg")
                            put("data", screenshotJpegBase64)
                        }
                    )
                )
            }
        }
        val body = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().put("parts", parts))
            })
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
        val code = conn.responseCode
        return if (code in 200..299) {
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
            val errMsg = runCatching {
                val raw = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                JSONObject(raw).optJSONObject("error")?.optString("message") ?: raw.take(120)
            }.getOrNull()
            ApiResponse(null, "Gemini HTTP $code${if (!errMsg.isNullOrBlank()) ": $errMsg" else ""}")
        }
    }

    private fun discoverAvailableGeminiModel(encodedKey: String): String? {
        return runCatching {
            val url = "https://generativelanguage.googleapis.com/v1beta/models?key=$encodedKey"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 10_000
            }
            if (conn.responseCode !in 200..299) return null
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val models = json.optJSONArray("models") ?: return null
            var fallbackName: String? = null
            for (i in 0 until models.length()) {
                val m = models.optJSONObject(i) ?: continue
                val methods = m.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
                if (!methods.contains("generateContent")) continue
                val name = m.optString("name").removePrefix("models/")
                if (name.contains("flash", true)) return name
                if (fallbackName == null) fallbackName = name
            }
            fallbackName
        }.getOrNull()
    }
}
