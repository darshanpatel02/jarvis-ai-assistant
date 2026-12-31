package com.jarvis.assistant.voice

import kotlin.math.min

/**
 * Phonetic + multilingual wake-word matcher so names like "Chikku", "Chikki",
 * "Sakura", "Bhavish", "Jarvis" trigger reliably across English, Hindi,
 * Kannada, and Gujarati SpeechRecognizer transcripts.
 */
object WakeWordMatcher {

    private val translitMap = mapOf(
        // Devanagari common wake-word syllables & popular names
        "चिक्कू" to "chikku", "चिक्की" to "chikki", "चिकू" to "chiku", "चीकू" to "chiku",
        "हे" to "hey", "ओके" to "ok", "हाय" to "hi", "सुनो" to "suno", "सुन" to "sun",
        "सकुरा" to "sakura", "भविस" to "bhavish", "भविष्य" to "bhavish",
        "जार्विस" to "jarvis", "अल्ट्रॉन" to "ultron", "काई" to "kai",
        // Kannada common wake words
        "ಹೇ" to "hey", "ಚಿಕ್ಕು" to "chikku", "ಚಿಕ್ಕಿ" to "chikki", "ಜಾರ್ವಿಸ್" to "jarvis",
        // Gujarati common wake words
        "હે" to "hey", "ચિક્કુ" to "chikku", "ચિક્કી" to "chikki", "જાર્વિસ" to "jarvis"
    )

    fun normalizeForWake(input: String): String {
        var out = input.lowercase().trim()
        translitMap.forEach { (native, latin) ->
            out = out.replace(native, " $latin ")
        }
        return out.replace(Regex("""\s+"""), " ").trim()
    }

    private fun phoneticSkeleton(word: String): String {
        return word.lowercase()
            .replace(Regex("""[^a-z0-9]"""), "")
            .replace("ck", "k")
            .replace("ch", "c")
            .replace("ph", "f")
            .replace("oo", "u")
            .replace("ee", "i")
            .replace(Regex("""(.)\1+"""), "$1") // collapse double letters: chikku -> ciku
    }

    private fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                dp[j] = if (a[i - 1] == b[j - 1]) prev
                else 1 + min(prev, min(dp[j], dp[j - 1]))
                prev = temp
            }
        }
        return dp[b.length]
    }

    /**
     * Returns null if wake word not matched, or the trailing command text (empty string if only wake word).
     */
    fun extractWakeRemainder(phrases: List<String>, assistantName: String): String? {
        val targetClean = assistantName.lowercase().trim()
        if (targetClean.isBlank()) return null
        val targetSkel = phoneticSkeleton(targetClean)

        for (raw in phrases) {
            val norm = normalizeForWake(raw)
            val prefixes = listOf("hey ", "ok ", "hi ", "hello ", "suno ", "sun ")
            // Direct prefix + name check
            for (p in prefixes) {
                val exact = "$p$targetClean"
                if (norm.contains(exact)) {
                    return norm.substringAfter(exact).trim()
                }
            }
            if (norm == targetClean || norm.startsWith("$targetClean ")) {
                return norm.removePrefix(targetClean).trim()
            }

            // Fuzzy token check (handles "hey chikki" / "hey chiku" / "hey cheeku" for "Chikku")
            val words = norm.split(" ").filter { it.isNotBlank() }
            for (i in words.indices) {
                val w = words[i].replace(Regex("""[^a-z0-9]"""), "")
                if (w.length < 3) continue
                val skel = phoneticSkeleton(w)
                val maxDist = if (targetSkel.length >= 5) 2 else 1
                if (skel == targetSkel || editDistance(skel, targetSkel) <= maxDist) {
                    val hasWakePrefix = i > 0 && words[i - 1] in listOf("hey", "ok", "hi", "hello", "suno", "sun", "a")
                    if (hasWakePrefix || words.size <= 3) {
                        return words.drop(i + 1).joinToString(" ").trim()
                    }
                }
            }
        }
        return null
    }
}
