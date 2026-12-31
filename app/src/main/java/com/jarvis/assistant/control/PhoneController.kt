package com.jarvis.assistant.control

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Environment
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import androidx.core.content.FileProvider
import com.jarvis.assistant.service.AssistantAccessibilityService
import com.jarvis.assistant.service.AssistantNotificationService
import kotlinx.coroutines.delay
import java.io.File

class PhoneController(private val context: Context) {

    data class InstalledApp(val label: String, val packageName: String)

    fun listLaunchableApps(): List<InstalledApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolves = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        return resolves.map {
            InstalledApp(
                label = it.loadLabel(pm).toString(),
                packageName = it.activityInfo.packageName
            )
        }.distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
    }

    fun openAppByName(spokenName: String): Pair<Boolean, String> {
        val query = spokenName.trim().lowercase()
        val aliases = mapOf(
            "gpay" to "google pay",
            "g pay" to "google pay",
            "google pay" to "google pay",
            "phonepe" to "phonepe",
            "phone pe" to "phonepe",
            "paytm" to "paytm",
            "yt" to "youtube",
            "insta" to "instagram",
            "wa" to "whatsapp",
            "wp" to "whatsapp",
            "fb" to "facebook",
            "maps" to "maps",
            "cam" to "camera",
            "browser" to "chrome"
        )
        val normalized = aliases[query] ?: query
        val apps = listLaunchableApps()
        val match = apps.firstOrNull { it.label.lowercase() == normalized }
            ?: apps.firstOrNull { it.label.lowercase().startsWith(normalized) }
            ?: apps.firstOrNull { it.label.lowercase().contains(normalized) }
            ?: apps.firstOrNull { normalized.contains(it.label.lowercase()) }

        return if (match != null) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(match.packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                true to "Opening ${match.label}."
            } else {
                false to "Found ${match.label}, but it cannot be launched."
            }
        } else {
            false to "I couldn't find an app named $spokenName on your phone."
        }
    }

    fun findRecentDownloads(keyword: String? = null, limit: Int = 5): List<File> {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        val all = dir.listFiles()
            ?.filter { it.isFile }
            ?.sortedByDescending { it.lastModified() }
            ?: return emptyList()
        if (keyword.isNullOrBlank()) return all.take(limit)
        val filtered = all.filter { it.name.contains(keyword, ignoreCase = true) }
        return if (filtered.isNotEmpty()) filtered.take(limit) else all.take(limit)
    }

    suspend fun shareDownloadToWhatsApp(contactName: String, fileKeyword: String = ""): String {
        val files = findRecentDownloads(fileKeyword.ifBlank { null }, limit = 3)
        val targetFile = files.firstOrNull()
            ?: return "No downloaded file found in Downloads folder for $contactName."

        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", targetFile)
        }.getOrElse {
            return "Unable to access file ${targetFile.name}: ${it.message}"
        }

        val mime = when {
            targetFile.name.endsWith(".pdf", true) -> "application/pdf"
            targetFile.name.endsWith(".png", true) -> "image/png"
            targetFile.name.endsWith(".jpg", true) || targetFile.name.endsWith(".jpeg", true) -> "image/jpeg"
            else -> "*/*"
        }

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            setPackage("com.whatsapp")
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val launched = runCatching { context.startActivity(shareIntent) }.isSuccess
        if (!launched) return "WhatsApp is not installed on this phone."

        val acc = accessibility()
            ?: return "Opened WhatsApp share for ${targetFile.name}. Select $contactName and tap Send."

        delay(1300)
        // Search or tap contact inside WhatsApp Share picker
        if (acc.clickByText("Search")) {
            delay(600)
            acc.typeTextInFocusedOrIndex(contactName, submitIme = false)
            delay(900)
        }
        if (acc.clickByText(contactName)) {
            delay(700)
            acc.clickByText("Send")
            delay(900)
            acc.clickByText("Send")
            return "Sent ${targetFile.name} to $contactName on WhatsApp!"
        }
        return "Opened WhatsApp with ${targetFile.name}. Please select $contactName and tap Send."
    }

    fun readLatestNotifications(): String {
        if (!AssistantNotificationService.isConnected) {
            return "Notification Access is not enabled yet. Enable it in Apps & Setup so I can read notifications and SMS alerts."
        }
        val items = AssistantNotificationService.getRecent(5)
        if (items.isEmpty()) return "You have no recent unread notifications."
        return items.joinToString(". ") { "${it.title}: ${it.text}" }
    }

    fun getLatestOtpCode(): String? = AssistantNotificationService.getLatestOtp()

    suspend fun automateYouTubeSearchAndPlay(query: String): String {
        val clean = query.trim()
        val ytIntent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage("com.google.android.youtube")
            putExtra("query", clean)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching { context.startActivity(ytIntent) }.isSuccess
        if (!launched) openAppByName("youtube")
        val acc = accessibility() ?: return "Opening YouTube for $clean."
        delay(1600)
        if (!launched && (acc.clickByText("Search") || acc.clickByText("Search YouTube"))) {
            delay(700)
            acc.typeTextInFocusedOrIndex(clean, submitIme = true)
            delay(1400)
        }
        val items = acc.dumpInteractiveElements(30)
        val videoItem = items.firstOrNull {
            it.clickable && it.label().length > 10 &&
                !it.label().contains("Search", true) &&
                !it.label().contains("Filter", true) &&
                !it.label().contains("Subscribe", true)
        }
        if (videoItem != null) {
            acc.tapByIndex(videoItem.index)
            return "Playing $clean on YouTube."
        }
        return "Searched YouTube for $clean."
    }

    suspend fun automateWhatsAppMessage(contactName: String, message: String): String {
        val contact = findContactNumber(contactName)
        if (contact != null) {
            val digits = contact.second.filter { it.isDigit() }
            val phone = if (digits.length == 10) "91$digits" else digits
            val uri = Uri.parse("https://api.whatsapp.com/send?phone=$phone&text=${Uri.encode(message)}")
            val waIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(waIntent) }.isSuccess) {
                val acc = accessibility() ?: return "Opened WhatsApp chat with ${contact.first}. Tap Send."
                delay(1400)
                if (acc.clickByText("Send")) return "Sent WhatsApp message to ${contact.first}."
                return "Typed '$message' for ${contact.first} on WhatsApp."
            }
        }

        val (opened, _) = openAppByName("whatsapp")
        if (!opened) return "WhatsApp is not installed on this phone."
        val acc = accessibility() ?: return "Opened WhatsApp. Enable Accessibility to auto-send."
        delay(1200)
        if (acc.clickByText("Search")) {
            delay(700)
            acc.typeTextInFocusedOrIndex(contactName, submitIme = false)
            delay(1000)
            if (acc.clickByText(contactName)) {
                delay(800)
                if (acc.typeTextInFocusedOrIndex(message, submitIme = false)) {
                    delay(500)
                    if (acc.clickByText("Send")) return "Sent '$message' to $contactName on WhatsApp."
                }
            }
        }
        return "Opened WhatsApp for $contactName. Please review and tap Send."
    }

    suspend fun automateUpiPaymentFlow(
        recipientName: String,
        amount: String,
        appPreference: String = "google pay"
    ): String {
        val (opened, _) = openAppByName(appPreference)
        if (!opened) {
            val upiIntent = Intent(Intent.ACTION_VIEW).apply {
                data = Uri.parse("upi://pay?pn=${Uri.encode(recipientName)}&am=${Uri.encode(amount)}&cu=INR")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return try {
                context.startActivity(upiIntent)
                "Opened UPI payment chooser for ₹$amount to $recipientName. Please enter your UPI PIN securely."
            } catch (_: Exception) {
                "No UPI payment app found on your phone."
            }
        }

        val acc = accessibility()
            ?: return "Opened $appPreference. Enable Accessibility to navigate to $recipientName automatically."

        delay(1600)
        val searchClicked = acc.clickByText("Pay anyone") ||
            acc.clickByText("Pay phone number") ||
            acc.clickByText("Pay contacts") ||
            acc.clickByText("Search")

        if (searchClicked) {
            delay(900)
            acc.typeTextInFocusedOrIndex(recipientName, submitIme = false)
            delay(1200)
            if (acc.clickByText(recipientName)) {
                delay(1000)
                acc.clickByText("Pay")
                delay(800)
                acc.typeTextInFocusedOrIndex(amount, submitIme = false)
                delay(600)
                acc.clickByText("Proceed") || acc.clickByText("Pay ₹$amount") || acc.clickByText("Send")
                delay(1000)
            }
        }

        return if (acc.isSecureUpiPinScreen()) {
            "UPI PIN screen is ready for ₹$amount to $recipientName. Please enter your PIN securely on screen."
        } else {
            "Prepared $appPreference for ₹$amount to $recipientName. Please confirm and enter your UPI PIN securely."
        }
    }

    fun webSearch(query: String): String {
        val intent = Intent(Intent.ACTION_WEB_SEARCH).apply {
            putExtra(SearchManager.QUERY, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (runCatching { context.startActivity(intent) }.isSuccess) {
            "Searching Google for $query."
        } else {
            val browser = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=${Uri.encode(query)}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(browser)
            "Opened Chrome search for $query."
        }
    }

    fun setFlashlight(enabled: Boolean): Pair<Boolean, String> {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cm.cameraIdList.firstOrNull()
                ?: return false to "No camera flash found."
            cm.setTorchMode(cameraId, enabled)
            true to if (enabled) "Flashlight turned on." else "Flashlight turned off."
        } catch (e: Exception) {
            false to "Could not toggle flashlight: ${e.message}"
        }
    }

    fun adjustVolume(direction: Int): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        return when (direction) {
            AudioManager.ADJUST_RAISE -> "Volume increased."
            AudioManager.ADJUST_LOWER -> "Volume decreased."
            AudioManager.ADJUST_MUTE -> "Media muted."
            AudioManager.ADJUST_UNMUTE -> "Media unmuted."
            else -> "Volume updated."
        }
    }

    fun setAlarm(hour: Int, minute: Int, label: String = "Assistant Alarm"): Pair<Boolean, String> {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true to "Alarm set for %02d:%02d.".format(hour, minute)
        } catch (e: Exception) {
            false to "Could not set alarm: ${e.message}"
        }
    }

    fun findContactNumber(nameQuery: String): Pair<String, String>? {
        return try {
            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            val cursor = context.contentResolver.query(
                uri,
                projection,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%${nameQuery.trim()}%"),
                null
            )
            cursor?.use {
                if (it.moveToFirst()) return it.getString(0) to it.getString(1)
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun callContactOrNumber(target: String): Pair<Boolean, String> {
        val digits = target.filter { it.isDigit() || it == '+' }
        val (displayName, number) = if (digits.length >= 7) {
            target to digits
        } else {
            findContactNumber(target) ?: return false to "I couldn't find $target in your contacts."
        }
        return try {
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$number")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true to "Calling $displayName now."
        } catch (_: SecurityException) {
            val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(dialIntent)
            true to "Opening dialer for $displayName."
        }
    }

    fun openSettingScreen(action: String, spokenName: String): String {
        runCatching {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        return "Opening $spokenName settings."
    }

    fun openWifiSettings() = openSettingScreen(Settings.ACTION_WIFI_SETTINGS, "Wi-Fi")

    fun openCamera(): String {
        val intent = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { context.startActivity(intent) }.isSuccess) {
            "Opening Camera."
        } else {
            openAppByName("camera").second
        }
    }

    fun navigateTo(place: String): String {
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("google.navigation:q=${Uri.encode(place.trim())}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { context.startActivity(intent) }.isSuccess) {
            "Starting navigation to $place."
        } else {
            webSearch("directions to $place")
        }
    }

    fun getBatteryPercent(): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager
        val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (pct in 0..100) "Battery is at $pct percent." else "Battery status unavailable."
    }

    fun getCurrentTimeAndDate(): String {
        val fmt = java.text.SimpleDateFormat("h:mm a, EEEE d MMMM", java.util.Locale.getDefault())
        return "It is ${fmt.format(java.util.Date())}."
    }

    fun accessibility(): AssistantAccessibilityService? = AssistantAccessibilityService.instance
}
