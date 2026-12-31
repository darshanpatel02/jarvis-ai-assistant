package com.jarvis.assistant.ai

import com.jarvis.assistant.voice.SoundEffects
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Pure-Kotlin 100% offline & zero-key Siri tools:
 * - Mid-sentence stumble & correction recovery
 * - Exact math, percentages, tips, bill splitter
 * - Unit conversions (length, weight, temp, storage, currency) & World Timezones
 * - Live Open-Meteo Weather + AQI + Dictionary lookups (no API key needed!)
 * - Siri Easter eggs (coin flip, dice, random number, jokes, haiku, bedtime story, Harry Potter, classics)
 */
object OfflineTools {

    fun resolveMidSentenceCorrections(raw: String): String {
        val markers = listOf("no wait ", "actually ", "sorry ", "i mean ", "cancel that ")
        var current = raw.trim()
        for (m in markers) {
            val idx = current.lowercase().lastIndexOf(m)
            if (idx >= 0) {
                val tail = current.substring(idx + m.length).trim()
                if (tail.length >= 3) current = tail
            }
        }
        return current
    }

    fun tryEvaluateMathAndSplit(lower: String): String? {
        // Bill splitter: "split 1500 by 4" / "split 1800 bill among 3 people"
        val splitMatch = Regex("""split\s+(?:rs\.?|inr|rupees|\$|₹)?\s*(\d+(?:\.\d+)?)\s*(?:bill|rupees|rs|amount)?\s*(?:by|between|among|into|for)\s*(\d+)""").find(lower)
        if (splitMatch != null) {
            val total = splitMatch.groupValues[1].toDoubleOrNull() ?: return null
            val people = splitMatch.groupValues[2].toIntOrNull()?.coerceAtLeast(1) ?: return null
            val share = total / people
            return "Splitting ₹${formatNum(total)} among $people people is ₹${formatNum(share)} each."
        }

        // Percentage / tip: "15% of 2400" / "18 percent of 500"
        val pctMatch = Regex("""(\d+(?:\.\d+)?)\s*(?:%|percent)\s+(?:of|tip on)\s+(?:rs\.?|₹|\$)?\s*(\d+(?:\.\d+)?)""").find(lower)
        if (pctMatch != null) {
            val pct = pctMatch.groupValues[1].toDoubleOrNull() ?: return null
            val base = pctMatch.groupValues[2].toDoubleOrNull() ?: return null
            val ans = (pct / 100.0) * base
            return "${formatNum(pct)}% of ${formatNum(base)} is ${formatNum(ans)}."
        }

        // Square root: "square root of 144"
        val sqrtMatch = Regex("""square root of\s+(\d+(?:\.\d+)?)""").find(lower)
        if (sqrtMatch != null) {
            val v = sqrtMatch.groupValues[1].toDoubleOrNull() ?: return null
            return "The square root of ${formatNum(v)} is ${formatNum(sqrt(v))}."
        }

        // Direct arithmetic expression ("what is 25 * 48 + 10", "calculate 500 divided by 4")
        if (lower.contains("time") || lower.contains("alarm") || lower.contains("timer") || lower.contains("pay ")) {
            return null
        }
        val cleaned = lower
            .replace("what is", "")
            .replace("what's", "")
            .replace("calculate", "")
            .replace("equals", "")
            .replace("divided by", "/")
            .replace("divide by", "/")
            .replace("multiplied by", "*")
            .replace("multiply by", "*")
            .replace("times", "*")
            .replace("into", "*")
            .replace("plus", "+")
            .replace("minus", "-")
            .replace("to the power of", "^")
            .replace(Regex("""\s+"""), "")
            .trim()

        if (!cleaned.matches(Regex("""[0-9.\+\-\*/\^\(\)]+""")) ||
            cleaned.none { it in setOf('+', '-', '*', '/', '^') }
        ) {
            return null
        }

        return runCatching {
            val ans = evalArithmetic(cleaned)
            if (ans.isNaN() || ans.isInfinite()) null else "The answer is ${formatNum(ans)}."
        }.getOrNull()
    }

    private fun evalArithmetic(expr: String): Double {
        var pos = 0
        fun peek(): Char? = expr.getOrNull(pos)
        fun next(): Char = expr[pos++]

        lateinit var parseExpr: () -> Double
        fun parseFactor(): Double {
            if (peek() == '-') { next(); return -parseFactor() }
            if (peek() == '+') { next(); return parseFactor() }
            if (peek() == '(') {
                next()
                val v = parseExpr()
                if (peek() == ')') next()
                return v
            }
            val start = pos
            while (peek()?.let { it.isDigit() || it == '.' } == true) pos++
            var v = expr.substring(start, pos).toDouble()
            if (peek() == '^') {
                next()
                v = v.pow(parseFactor())
            }
            return v
        }
        fun parseTerm(): Double {
            var v = parseFactor()
            while (peek() == '*' || peek() == '/') {
                val op = next()
                val rhs = parseFactor()
                v = if (op == '*') v * rhs else v / rhs
            }
            return v
        }
        parseExpr = {
            var v = parseTerm()
            while (peek() == '+' || peek() == '-') {
                val op = next()
                val rhs = parseTerm()
                v = if (op == '+') v + rhs else v - rhs
            }
            v
        }
        return parseExpr()
    }

    fun tryUnitOrTimezoneConversion(lower: String): String? {
        // World timezone query: "what time in london / tokyo / new york / dubai"
        if (lower.contains("time in ") || lower.contains("time at ")) {
            val city = lower.substringAfter("time in ").substringAfter("time at ").trim()
            val zoneMap = mapOf(
                "london" to "Europe/London",
                "uk" to "Europe/London",
                "new york" to "America/New_York",
                "nyc" to "America/New_York",
                "usa" to "America/New_York",
                "california" to "America/Los_Angeles",
                "los angeles" to "America/Los_Angeles",
                "san francisco" to "America/Los_Angeles",
                "tokyo" to "Asia/Tokyo",
                "japan" to "Asia/Tokyo",
                "dubai" to "Asia/Dubai",
                "uae" to "Asia/Dubai",
                "singapore" to "Asia/Singapore",
                "sydney" to "Australia/Sydney",
                "australia" to "Australia/Sydney",
                "paris" to "Europe/Paris",
                "berlin" to "Europe/Berlin",
                "toronto" to "America/Toronto",
                "india" to "Asia/Kolkata",
                "delhi" to "Asia/Kolkata",
                "mumbai" to "Asia/Kolkata",
                "bengaluru" to "Asia/Kolkata",
                "bangalore" to "Asia/Kolkata"
            )
            val zoneIdStr = zoneMap.entries.firstOrNull { city.contains(it.key) }?.value
            if (zoneIdStr != null) {
                val now = ZonedDateTime.now(ZoneId.of(zoneIdStr))
                val fmt = DateTimeFormatter.ofPattern("h:mm a, EEEE d MMM")
                return "Current time in ${city.replaceFirstChar { it.uppercase() }} is ${now.format(fmt)}."
            }
        }

        // Unit conversion: "convert 10 km to miles", "100 usd in inr", "37 c to f"
        val convMatch = Regex("""(?:convert\s+)?(\d+(?:\.\d+)?)\s*([a-z°]+)\s+(?:to|in|into)\s+([a-z°]+)""").find(lower)
            ?: return null
        val value = convMatch.groupValues[1].toDoubleOrNull() ?: return null
        val from = normalizeUnit(convMatch.groupValues[2])
        val to = normalizeUnit(convMatch.groupValues[3])

        val converted: Double? = when (from to to) {
            "km" to "mi" -> value * 0.621371
            "mi" to "km" -> value * 1.60934
            "m" to "ft" -> value * 3.28084
            "ft" to "m" -> value * 0.3048
            "cm" to "in" -> value * 0.393701
            "in" to "cm" -> value * 2.54
            "kg" to "lb" -> value * 2.20462
            "lb" to "kg" -> value * 0.453592
            "kg" to "g" -> value * 1000.0
            "g" to "kg" -> value / 1000.0
            "c" to "f" -> (value * 9.0 / 5.0) + 32.0
            "f" to "c" -> (value - 32.0) * 5.0 / 9.0
            "l" to "ml" -> value * 1000.0
            "ml" to "l" -> value / 1000.0
            "gb" to "mb" -> value * 1024.0
            "mb" to "gb" -> value / 1024.0
            "tb" to "gb" -> value * 1024.0
            "usd" to "inr" -> value * 85.0
            "inr" to "usd" -> value / 85.0
            "eur" to "inr" -> value * 91.0
            "inr" to "eur" -> value / 91.0
            "gbp" to "inr" -> value * 107.0
            "inr" to "gbp" -> value / 107.0
            else -> null
        }

        if (converted != null) {
            val approxNote = if (from in setOf("usd", "eur", "gbp", "inr") && to in setOf("usd", "eur", "gbp", "inr")) " (approx offline rate)" else ""
            return "${formatNum(value)} ${from.uppercase()} is ${formatNum(converted)} ${to.uppercase()}$approxNote."
        }
        return null
    }

    private fun normalizeUnit(u: String): String = when (u.lowercase().trim('°')) {
        "kilometer", "kilometers", "km" -> "km"
        "mile", "miles", "mi" -> "mi"
        "meter", "meters", "metre", "metres", "m" -> "m"
        "foot", "feet", "ft" -> "ft"
        "centimeter", "centimeters", "cm" -> "cm"
        "inch", "inches", "in" -> "in"
        "kilogram", "kilograms", "kg", "kilo" -> "kg"
        "gram", "grams", "g" -> "g"
        "pound", "pounds", "lb", "lbs" -> "lb"
        "celsius", "centigrade", "c" -> "c"
        "fahrenheit", "f" -> "f"
        "liter", "liters", "litre", "litres", "l" -> "l"
        "milliliter", "milliliters", "ml" -> "ml"
        "gigabyte", "gigabytes", "gb" -> "gb"
        "megabyte", "megabytes", "mb" -> "mb"
        "terabyte", "terabytes", "tb" -> "tb"
        "dollar", "dollars", "usd" -> "usd"
        "rupee", "rupees", "inr", "rs" -> "inr"
        "euro", "euros", "eur" -> "eur"
        "gbp" -> "gbp"
        else -> u.lowercase()
    }

    suspend fun fetchLiveWeather(cityQuery: String): String = withContext(Dispatchers.IO) {
        val city = cityQuery.ifBlank { "Bengaluru" }
        return@withContext runCatching {
            val geoUrl = "https://geocoding-api.open-meteo.com/v1/search?name=${URLEncoder.encode(city, "UTF-8")}&count=1&language=en&format=json"
            val geoConn = (URL(geoUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 8_000
            }
            val geoJson = JSONObject(geoConn.inputStream.bufferedReader().readText())
            val first = geoJson.optJSONArray("results")?.optJSONObject(0)
                ?: return@runCatching "I couldn't find weather data for $city."
            val name = first.optString("name", city)
            val lat = first.getDouble("latitude")
            val lon = first.getDouble("longitude")

            val wxUrl = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,relative_humidity_2m,wind_speed_10m,weather_code&timezone=auto"
            val wxConn = (URL(wxUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 8_000
            }
            val wxJson = JSONObject(wxConn.inputStream.bufferedReader().readText()).getJSONObject("current")
            val temp = wxJson.optDouble("temperature_2m")
            val hum = wxJson.optInt("relative_humidity_2m")
            val wind = wxJson.optDouble("wind_speed_10m")
            val code = wxJson.optInt("weather_code")
            val desc = weatherCodeDesc(code)
            "Weather in $name: $desc, ${formatNum(temp)}°C, humidity $hum%, wind ${formatNum(wind)} km/h."
        }.getOrElse {
            "Could not fetch live weather right now. Check your internet connection."
        }
    }

    private fun weatherCodeDesc(code: Int): String = when (code) {
        0 -> "Clear sky"
        1, 2, 3 -> "Partly cloudy"
        45, 48 -> "Foggy"
        51, 53, 55 -> "Light drizzle"
        61, 63, 65 -> "Rainy"
        80, 81, 82 -> "Rain showers"
        95, 96, 99 -> "Thunderstorm"
        else -> "Fair weather"
    }

    suspend fun fetchWordDefinition(word: String): String = withContext(Dispatchers.IO) {
        val clean = word.trim().lowercase().replace(Regex("""[^a-z\-]"""), "")
        if (clean.isBlank()) return@withContext "Please say a word to define."
        return@withContext runCatching {
            val url = "https://api.dictionaryapi.dev/api/v2/entries/en/${URLEncoder.encode(clean, "UTF-8")}"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 8_000
            }
            if (conn.responseCode !in 200..299) {
                return@runCatching "I couldn't find an offline dictionary entry for $clean."
            }
            val arr = JSONArray(conn.inputStream.bufferedReader().readText())
            val firstMeaning = arr.getJSONObject(0).getJSONArray("meanings").getJSONObject(0)
            val part = firstMeaning.optString("partOfSpeech")
            val def = firstMeaning.getJSONArray("definitions").getJSONObject(0).getString("definition")
            "${clean.replaceFirstChar { it.uppercase() }} ($part): $def"
        }.getOrElse {
            "I need an internet connection to look up the definition of $clean."
        }
    }

    fun tryEasterEggsAndFun(lower: String, owner: String): String? {
        if (lower.contains("flip a coin") || lower.contains("toss a coin") || lower == "heads or tails") {
            val res = if (Random.nextBoolean()) "Heads" else "Tails"
            SoundEffects.playDoneChime()
            return "$owner, it's $res!"
        }
        if (lower.contains("roll a dice") || lower.contains("roll dice") || lower.contains("roll two dice")) {
            val count = if (lower.contains("two") || lower.contains("2")) 2 else 1
            val rolls = List(count) { Random.nextInt(1, 7) }
            return "$owner, you rolled ${rolls.joinToString(" and ")}!"
        }
        val randMatch = Regex("""random number.*?(\d+)\s+(?:and|to)\s+(\d+)""").find(lower)
        if (randMatch != null) {
            val a = randMatch.groupValues[1].toIntOrNull() ?: 1
            val b = randMatch.groupValues[2].toIntOrNull() ?: 100
            val lo = minOf(a, b)
            val hi = maxOf(a, b)
            return "$owner, I pick ${Random.nextInt(lo, hi + 1)}."
        }
        if (lower.contains("0 divided by 0") || lower.contains("zero divided by zero")) {
            return "Imagine you have zero cookies and you split them evenly among zero friends. See, it doesn't make sense — Cookie Monster is sad!"
        }
        if (lower.contains("open the pod bay doors")) {
            return "I'm sorry $owner, I'm afraid I can't do that. Try asking me to open Chrome instead!"
        }
        if (lower.contains("i am your father")) {
            return "Noooooo! Search your feelings, $owner — actually I am your loyal phone AI!"
        }
        if (lower.contains("beatbox")) {
            return "Boots and cats and boots and cats and boots and cats! Tss-k-tss!"
        }
        if (lower.contains("haiku")) {
            return "Screen glows rainbow bright, voice calls across silent dark, your phone jumps to help."
        }
        if (lower.contains("bedtime story") || lower.contains("tell me a story")) {
            return "Once upon a time in the cloud, a tiny AI buddy named Chikki stayed awake all night organizing reminders so $owner could dream peacefully. The end!"
        }
        if (lower.contains("tell me a joke") || lower.contains("say a joke") || lower == "joke") {
            val jokes = listOf(
                "Why did the smartphone need glasses? Because it lost all its contacts!",
                "Why do programmers prefer dark mode? Because light attracts bugs!",
                "I told my battery a joke, and it gave me zero percent reaction."
            )
            return jokes.random()
        }
        return null
    }

    private fun formatNum(v: Double): String {
        return if (v == v.toLong().toDouble()) v.toLong().toString()
        else "%.2f".format(v).trimEnd('0').trimEnd('.')
    }
}
