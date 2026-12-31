package com.jarvis.assistant.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

enum class CharacterStyle(val displayName: String, val tagline: String, val defaultAccentHex: String) {
    CHIBI_BUDDY("Chibi Buddy (Video)", "Cute dumpling mascot with headphones, laptop & chat props", "#FF6B8B"),
    ANIME_GIRL("Anime Girl (Sakura)", "Cyber headphones, sakura glow & live props", "#F472B6"),
    ANIME_BOY("Anime Boy (Kai)", "Spiky tech hair, holo visor & live props", "#00E5FF"),
    CYBER_PET("Cyber Pet (Nova)", "Adorable glowing holo-fox companion", "#38BDF8"),
    JARVIS("Jarvis Core", "Iron-Man style cyan holographic HUD", "#00E5FF"),
    ULTRON("Ultron Prime", "Titanium sentinel with crimson neural eyes", "#EF4444"),
    CUSTOM("Custom Image", "Use your own photo or anime character", "#A855F7")
}

enum class VoicePreset(
    val displayName: String,
    val pitch: Float,
    val speed: Float,
    val preferFemale: Boolean?,
    val description: String
) {
    GIRL("Girl / Sakura", 1.22f, 1.04f, true, "Natural expressive female voice"),
    BOY("Boy / Bhavish", 0.96f, 1.05f, false, "Friendly energetic male voice"),
    JARVIS("Jarvis (Deep)", 0.84f, 0.98f, false, "Calm, intelligent AI voice"),
    ULTRON("Ultron (Robotic)", 0.68f, 0.92f, false, "Deep commanding resonant voice"),
    PET("Pet / Chibi", 1.48f, 1.12f, true, "Cheerful playful companion voice")
}

enum class HudTheme(val displayName: String, val primaryHex: String, val secondaryHex: String) {
    RAINBOW_EDGE("Rainbow Edge (Video)", "#FF4D8D", "#00E5FF"),
    AURORA_PINK("Sakura Cyber", "#F472B6", "#00E5FF"),
    JARVIS_CYAN("Jarvis Arc", "#00E5FF", "#3B82F6"),
    ULTRON_RED("Ultron Crimson", "#EF4444", "#F97316"),
    EMERALD_MATRIX("Emerald Matrix", "#10B981", "#06B6D4"),
    ROYAL_GOLD("Stark Gold", "#FACC15", "#F97316")
}

enum class AssistantLanguage(
    val code: String,
    val displayName: String,
    val nativeName: String,
    val yesPrompt: String,
    val listeningLabel: String,
    val followUpHint: String,
    val wakeGreeting: String
) {
    ENGLISH_IN("en-IN", "English (India)", "English", "Okay Boss!", "Listening...", "Say next command, or \"bas\"", "Yes Boss, what can I do for you?"),
    HINDI("hi-IN", "Hindi", "हिन्दी", "ठीक है बॉस!", "सुन रहा हूँ...", "अगला काम बोलो, या \"बस\"", "हाँ बॉस, बोलिए क्या करना है?"),
    KANNADA("kn-IN", "Kannada", "ಕನ್ನಡ", "ಸರಿ ಬಾಸ್!", "ಕೇಳುತ್ತಿದ್ದೇನೆ...", "ಮುಂದಿನ ಕೆಲಸ ಹೇಳಿ, ಅಥವಾ \"ಸಾಕು\"", "ಹೌದು ಬಾಸ್, ಏನು ಮಾಡಬೇಕು ಹೇಳಿ?"),
    GUJARATI("gu-IN", "Gujarati", "ગુજરાતી", "બરાબર બોસ!", "સાંભળી રહ્યો છું...", "આગળનું કામ કહો, અથવા \"બસ\"", "હા બોસ, બોલો શું કરવાનું છે?"),
    TAMIL("ta-IN", "Tamil", "தமிழ்", "சரி பாஸ்!", "கேட்கிறேன்...", "அடுத்த வேலையைச் சொல்லுங்கள்", "சொல்லுங்க பாஸ், என்ன செய்ய வேண்டும்?"),
    TELUGU("te-IN", "Telugu", "తెలుగు", "సరే బాస్!", "వింటున్నాను...", "తర్వాతి పని చెప్పండి", "చెప్పండి బాస్, ఏం చేయాలి?"),
    MARATHI("mr-IN", "Marathi", "मराठी", "ठीक आहे बॉस!", "ऐकत आहे...", "पुढचे काम सांगा, किंवा \"बस\"", "हो बॉस, बोला काय करायचे?"),
    BENGALI("bn-IN", "Bengali", "বাংলা", "ঠিক আছে বস!", "শুনছি...", "পরের কাজ বলুন, বা \"ব্যস\"", "হ্যাঁ বস, বলুন কী করতে হবে?")
}

data class CustomCommand(
    val triggerPhrase: String,
    val actionType: String,
    val actionTarget: String,
    val replyText: String
)

data class ConversationEntry(
    val role: String, // "user" or "assistant"
    val text: String,
    val timestampMs: Long
)

class AssistantConfig(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("jarvis_assistant_prefs", Context.MODE_PRIVATE)

    var assistantName: String
        get() = prefs.getString("assistant_name", "Chikku") ?: "Chikku"
        set(value) = prefs.edit().putString("assistant_name", value.trim().ifEmpty { "Chikku" }).apply()

    var ownerTitle: String
        get() = prefs.getString("owner_title", "Boss") ?: "Boss"
        set(value) = prefs.edit().putString("owner_title", value.trim().ifEmpty { "Boss" }).apply()

    var characterStyle: CharacterStyle
        get() = CharacterStyle.entries.find {
            it.name == prefs.getString("character_style", CharacterStyle.CHIBI_BUDDY.name)
        } ?: CharacterStyle.CHIBI_BUDDY
        set(value) = prefs.edit().putString("character_style", value.name).apply()

    var customAvatarUri: String
        get() = prefs.getString("custom_avatar_uri", "") ?: ""
        set(value) = prefs.edit().putString("custom_avatar_uri", value).apply()

    var hudTheme: HudTheme
        get() = HudTheme.entries.find {
            it.name == prefs.getString("hud_theme", HudTheme.RAINBOW_EDGE.name)
        } ?: HudTheme.RAINBOW_EDGE
        set(value) = prefs.edit().putString("hud_theme", value.name).apply()

    var edgeGlowEnabled: Boolean
        get() = prefs.getBoolean("edge_glow_enabled", true)
        set(value) = prefs.edit().putBoolean("edge_glow_enabled", value).apply()

    var continuousFollowUp: Boolean
        get() = prefs.getBoolean("continuous_follow_up", true)
        set(value) = prefs.edit().putBoolean("continuous_follow_up", value).apply()

    var screenOffWakeEnabled: Boolean
        get() = prefs.getBoolean("screen_off_wake_enabled", true)
        set(value) = prefs.edit().putBoolean("screen_off_wake_enabled", value).apply()

    var announceNotificationsEnabled: Boolean
        get() = prefs.getBoolean("announce_notifications_enabled", false)
        set(value) = prefs.edit().putBoolean("announce_notifications_enabled", value).apply()

    var lastWakeDebug: String
        get() = prefs.getString("last_wake_debug", "Waiting to start...") ?: "Waiting to start..."
        set(value) = prefs.edit().putString("last_wake_debug", value).apply()

    var bubbleSizeDp: Int
        get() = prefs.getInt("bubble_size_dp", 78)
        set(value) = prefs.edit().putInt("bubble_size_dp", value.coerceIn(52, 120)).apply()

    var overlayX: Int
        get() = prefs.getInt("overlay_x", -1)
        set(value) = prefs.edit().putInt("overlay_x", value).apply()

    var overlayY: Int
        get() = prefs.getInt("overlay_y", -1)
        set(value) = prefs.edit().putInt("overlay_y", value).apply()

    var showFloatingBubble: Boolean
        get() = prefs.getBoolean("show_floating_bubble", false)
        set(value) = prefs.edit().putBoolean("show_floating_bubble", value).apply()

    var voicePreset: VoicePreset
        get() = VoicePreset.entries.find {
            it.name == prefs.getString("voice_preset", VoicePreset.GIRL.name)
        } ?: VoicePreset.GIRL
        set(value) = prefs.edit().putString("voice_preset", value.name).apply()

    var selectedSystemVoiceName: String
        get() = prefs.getString("selected_tts_voice", "") ?: ""
        set(value) = prefs.edit().putString("selected_tts_voice", value).apply()

    var customPitch: Float
        get() = prefs.getFloat("custom_pitch", voicePreset.pitch)
        set(value) = prefs.edit().putFloat("custom_pitch", value.coerceIn(0.5f, 2.0f)).apply()

    var customSpeed: Float
        get() = prefs.getFloat("custom_speed", voicePreset.speed)
        set(value) = prefs.edit().putFloat("custom_speed", value.coerceIn(0.5f, 2.0f)).apply()

    var language: AssistantLanguage
        get() = AssistantLanguage.entries.find {
            it.code == prefs.getString("language_code", AssistantLanguage.HINDI.code)
        } ?: AssistantLanguage.HINDI
        set(value) = prefs.edit().putString("language_code", value.code).apply()

    var wakeWordEnabled: Boolean
        get() = prefs.getBoolean("wake_word_enabled", true)
        set(value) = prefs.edit().putBoolean("wake_word_enabled", value).apply()

    var vadSensitivity: Int
        get() = prefs.getInt("vad_sensitivity", 650)
        set(value) = prefs.edit().putInt("vad_sensitivity", value.coerceIn(220, 3500)).apply()

    var aiProvider: String
        get() = prefs.getString("ai_provider", "GEMINI") ?: "GEMINI"
        set(value) = prefs.edit().putString("ai_provider", value).apply()

    var aiBaseUrl: String
        get() = prefs.getString("ai_base_url", "https://api.groq.com/openai/v1/chat/completions")
            ?: "https://api.groq.com/openai/v1/chat/completions"
        set(value) = prefs.edit().putString("ai_base_url", value.trim()).apply()

    var aiModelName: String
        get() = prefs.getString("ai_model_name", "llama-3.3-70b-versatile") ?: "llama-3.3-70b-versatile"
        set(value) = prefs.edit().putString("ai_model_name", value.trim()).apply()

    var geminiApiKey: String
        get() = prefs.getString("gemini_api_key", "") ?: ""
        set(value) = prefs.edit().putString("gemini_api_key", value.trim()).apply()

    // Parked Car Pin ("Where did I park?")
    fun saveParkedLocation(lat: Double, lng: Double, note: String = "") {
        prefs.edit()
            .putString("parked_lat", lat.toString())
            .putString("parked_lng", lng.toString())
            .putString("parked_note", note)
            .putLong("parked_ts", System.currentTimeMillis())
            .apply()
    }

    fun getParkedLocation(): Triple<Double, Double, String>? {
        val lat = prefs.getString("parked_lat", null)?.toDoubleOrNull() ?: return null
        val lng = prefs.getString("parked_lng", null)?.toDoubleOrNull() ?: return null
        val note = prefs.getString("parked_note", "") ?: ""
        return Triple(lat, lng, note)
    }

    // Personal Memory Vault & Family/Work Relationships (Siri Deep Personal Context)
    fun savePersonalFact(key: String, value: String) {
        val map = getPersonalFacts().toMutableMap()
        map[key.trim().lowercase()] = value.trim()
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        prefs.edit().putString("personal_vault_json", obj.toString()).apply()
    }

    fun getPersonalFacts(): Map<String, String> {
        val raw = prefs.getString("personal_vault_json", null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            buildMap {
                obj.keys().forEach { k -> put(k, obj.getString(k)) }
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun formatPersonalVaultSummary(): String {
        val facts = getPersonalFacts()
        if (facts.isEmpty()) return "none"
        return facts.entries.joinToString(" | ") { "${it.key}=${it.value}" }
    }

    fun saveNote(title: String, body: String, append: Boolean = false) {
        val map = getNotes().toMutableMap()
        val cleanTitle = title.trim().ifBlank { "Quick Note" }
        map[cleanTitle] = if (append && map.containsKey(cleanTitle)) {
            "${map[cleanTitle]}\n${body.trim()}"
        } else {
            body.trim()
        }
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        prefs.edit().putString("siri_notes_json", obj.toString()).apply()
    }

    fun getNotes(): Map<String, String> {
        val raw = prefs.getString("siri_notes_json", null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            buildMap { obj.keys().forEach { k -> put(k, obj.getString(k)) } }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun addListItem(listName: String, item: String) {
        val all = getLists().toMutableMap()
        val key = listName.trim().lowercase().ifBlank { "to-do" }
        val items = all[key]?.toMutableList() ?: mutableListOf()
        if (!items.any { it.equals(item.trim(), ignoreCase = true) }) {
            items.add(item.trim())
        }
        all[key] = items
        saveListsMap(all)
    }

    fun clearList(listName: String) {
        val all = getLists().toMutableMap()
        all.remove(listName.trim().lowercase())
        saveListsMap(all)
    }

    private fun saveListsMap(all: Map<String, List<String>>) {
        val obj = JSONObject()
        all.forEach { (k, v) -> obj.put(k, JSONArray(v)) }
        prefs.edit().putString("siri_lists_json", obj.toString()).apply()
    }

    fun getLists(): Map<String, List<String>> {
        val raw = prefs.getString("siri_lists_json", null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            buildMap {
                obj.keys().forEach { k ->
                    val arr = obj.getJSONArray(k)
                    put(k, buildList { for (i in 0 until arr.length()) add(arr.getString(i)) })
                }
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun saveRemindersJson(json: String) {
        prefs.edit().putString("siri_reminders_json", json).apply()
    }

    fun getRemindersJson(): String = prefs.getString("siri_reminders_json", "[]") ?: "[]"

    // Siri-style Conversation History
    fun appendConversation(role: String, text: String) {
        val list = getConversationHistory().toMutableList()
        list.add(ConversationEntry(role, text, System.currentTimeMillis()))
        val trimmed = list.takeLast(40)
        val arr = JSONArray()
        trimmed.forEach {
            arr.put(JSONObject().apply {
                put("role", it.role)
                put("text", it.text)
                put("ts", it.timestampMs)
            })
        }
        prefs.edit().putString("conversation_history_json", arr.toString()).apply()
    }

    fun getConversationHistory(): List<ConversationEntry> {
        val raw = prefs.getString("conversation_history_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(ConversationEntry(o.getString("role"), o.getString("text"), o.optLong("ts")))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun clearConversationHistory() {
        prefs.edit().remove("conversation_history_json").apply()
    }

    fun getCustomCommands(): List<CustomCommand> {
        val raw = prefs.getString("custom_commands_json", null) ?: return defaultCustomCommands()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        CustomCommand(
                            triggerPhrase = obj.getString("trigger"),
                            actionType = obj.getString("actionType"),
                            actionTarget = obj.optString("actionTarget", ""),
                            replyText = obj.optString("replyText", "")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            defaultCustomCommands()
        }
    }

    fun saveCustomCommands(commands: List<CustomCommand>) {
        val arr = JSONArray()
        commands.forEach { cmd ->
            arr.put(JSONObject().apply {
                put("trigger", cmd.triggerPhrase)
                put("actionType", cmd.actionType)
                put("actionTarget", cmd.actionTarget)
                put("replyText", cmd.replyText)
            })
        }
        prefs.edit().putString("custom_commands_json", arr.toString()).apply()
    }

    private fun defaultCustomCommands(): List<CustomCommand> = listOf(
        CustomCommand(
            triggerPhrase = "good night",
            actionType = "SPEAK",
            actionTarget = "",
            replyText = "Good night Boss! I am standing by whenever you call me."
        ),
        CustomCommand(
            triggerPhrase = "torch on",
            actionType = "FLASHLIGHT_ON",
            actionTarget = "",
            replyText = "Flashlight turned on, Boss."
        )
    )
}
