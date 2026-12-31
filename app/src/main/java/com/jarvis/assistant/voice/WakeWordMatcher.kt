package com.jarvis.assistant.voice

import kotlin.math.min

/**
 * High-recall phonetic + multilingual wake-word matcher so names like "Chikki",
 * "Chikku", "Sakura", "Bhavish", "Jarvis" trigger reliably across offline Vosk
 * partial streams and Google SpeechRecognizer transcripts in English, Hindi,
 * Kannada, and Gujarati.
 */
object WakeWordMatcher {

    private val translitMap = mapOf(
        // Devanagari common wake-word syllables & popular names
        "चिक्कू" to "chikku", "चिक्की" to "chikki", "चिकू" to "chiku", "चीकू" to "chiku",
        "चिकी" to "chikki", "हे" to "hey", "है" to "hey", "ओके" to "ok", "हाय" to "hi",
        "सुनो" to "suno", "सुन" to "sun", "ओए" to "oye",
        "सकुरा" to "sakura", "भविस" to "bhavish", "भविष्य" to "bhavish",
        "जार्विस" to "jarvis", "अल्ट्रॉन" to "ultron", "काई" to "kai",
        // Kannada common wake words
        "ಹೇ" to "hey", "ಚಿಕ್ಕು" to "chikku", "ಚಿಕ್ಕಿ" to "chikki", "ಚಿಕು" to "chiku", "ಜಾರ್ವಿಸ್" to "jarvis",
        // Gujarati common wake words
        "હે" to "hey", "ચિક્કુ" to "chikku", "ચિક્કી" to "chikki", "જાર્વિસ" to "jarvis"
    )

    private val wakePrefixes = setOf(
        "hey", "ok", "okay", "hi", "hello", "suno", "sun", "he", "hay", "ey", "oye", "oi", "a"
    )

    private val chikkiAsrAliases = setOf(
        "chikku", "chikki", "chiku", "cheeku", "cheeky", "chiki", "chick",
        "chucky", "chickey", "tiki", "chiqu", "cheeki", "cheeki"
    )

    private val chikkiMultiWordAliases = listOf(
        "check you", "check in", "check it", "chick you", "take you", "hey gg"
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
            .replace(Regex("""(.)\1+"""), "$1") // collapse double letters: chikku -> ciku, chikki -> ciki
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

        val isChikkiFamily = targetClean in setOf("chikku", "chikki", "chiku", "cheeku")
        val candidateTargets = buildSet {
            add(targetClean)
            if (isChikkiFamily) {
                add("chikku")
                add("chikki")
                add("chiku")
            }
        }

        val targetSkeletons = candidateTargets.map { phoneticSkeleton(it) }.distinct()

        for (raw in phrases) {
            val norm = normalizeForWake(raw)
            if (norm.isBlank()) continue

            // 1. Direct prefix + target check ("hey chikki ...", "he chikku ...")
            for (tgt in candidateTargets) {
                for (p in wakePrefixes) {
                    val exact = "$p $tgt"
                    val idx = norm.indexOf(exact)
                    if (idx >= 0) {
                        return norm.substring(idx + exact.length).trim()
                    }
                }
                if (norm == tgt || norm.startsWith("$tgt ")) {
                    return norm.removePrefix(tgt).trim()
                }
            }

            // 2. Common Indian ASR phonetic multi-word aliases for Chikki/Chikku
            if (isChikkiFamily) {
                for (phraseAlias in chikkiMultiWordAliases) {
                    for (p in listOf("hey", "ok", "hi", "he", "hay", "a")) {
                        val combo = "$p $phraseAlias"
                        val idx = norm.indexOf(combo)
                        if (idx >= 0) {
                            return norm.substring(idx + combo.length).trim()
                        }
                    }
                }
            }

            // 3. Token-level fuzzy + phonetic skeleton match
            val words = norm.split(" ").filter { it.isNotBlank() }
            for (i in words.indices) {
                val w = words[i].replace(Regex("""[^a-z0-9]"""), "")
                if (w.length < 3) continue
                val hasWakePrefix = i > 0 && words[i - 1].replace(Regex("""[^a-z]"""), "") in wakePrefixes

                if (isChikkiFamily && w in chikkiAsrAliases && (hasWakePrefix || words.size <= 3)) {
                    return words.drop(i + 1).joinToString(" ").trim()
                }

                val skel = phoneticSkeleton(w)
                val maxDistWithPrefix = 2
                val matched = targetSkeletons.any { tSkel ->
                    skel == tSkel ||
                        (hasWakePrefix && tSkel.length >= 4 && editDistance(skel, tSkel) <= maxDistWithPrefix) ||
                        (!hasWakePrefix && words.size <= 2 && tSkel.length >= 4 && editDistance(skel, tSkel) <= 1)
                }
                if (matched && (hasWakePrefix || words.size <= 2)) {
                    return words.drop(i + 1).joinToString(" ").trim()
                }
            }
        }
        return null
    }
}
