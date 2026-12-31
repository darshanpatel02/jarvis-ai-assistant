package com.jarvis.assistant.control

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.SearchManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.jarvis.assistant.data.AssistantConfig
import com.jarvis.assistant.service.AssistantAccessibilityService
import com.jarvis.assistant.service.AssistantNotificationService
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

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
            "browser" to "chrome",
            "mail" to "gmail"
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

    fun resolveRelationshipOrContactName(query: String, config: AssistantConfig): String {
        val clean = query.lowercase()
            .replace("my ", "")
            .trim()
        val facts = config.getPersonalFacts()
        return facts[clean] ?: facts["relation_$clean"] ?: query.trim()
    }

    // ---- Calls & Communications (Siri Phone / WhatsApp / Meet / SMS) ----

    @SuppressLint("MissingPermission")
    fun answerIncomingCall(): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
            val tm = context.getSystemService(TelecomManager::class.java)
            if (runCatching { tm?.acceptRingingCall() }.isSuccess) {
                return "Answering incoming call."
            }
        }
        val acc = accessibility()
        if (acc != null && (acc.clickByText("Answer") || acc.clickByText("Accept"))) {
            return "Answered incoming call."
        }
        return "Grant Answer Phone Calls or enable Accessibility permission to answer calls hands-free."
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun endOrRejectCall(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        ) {
            val tm = context.getSystemService(TelecomManager::class.java)
            if (runCatching { tm?.endCall() == true }.getOrDefault(false)) {
                return "Call ended."
            }
        }
        val acc = accessibility()
        if (acc != null && (acc.clickByText("End call") || acc.clickByText("End") || acc.clickByText("Decline"))) {
            return "Call ended."
        }
        return "Couldn't end the call automatically. Enable Answer Phone Calls or Accessibility permission."
    }

    @Suppress("DEPRECATION")
    fun setCallSpeakerphone(speakerOn: Boolean): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_IN_CALL
        am.isSpeakerphoneOn = speakerOn
        return if (speakerOn) "Switched call audio to speakerphone." else "Switched call audio to earpiece."
    }

    suspend fun startWhatsAppCall(contactQuery: String, videoCall: Boolean): String {
        val contact = findContactNumber(contactQuery)
        val display = contact?.first ?: contactQuery
        val (opened, _) = openAppByName("whatsapp")
        if (!opened) return "WhatsApp is not installed on this phone."
        val acc = accessibility() ?: return "Opened WhatsApp. Enable Accessibility to start the call automatically."
        delay(1200)
        if (acc.clickByText("Search")) {
            delay(600)
            acc.typeTextInFocusedOrIndex(display, submitIme = false)
            delay(900)
            if (acc.clickByText(display)) {
                delay(900)
                val targetBtn = if (videoCall) "Video call" else "Voice call"
                if (acc.clickByText(targetBtn)) {
                    return "Starting WhatsApp ${if (videoCall) "video" else "voice"} call with $display."
                }
            }
        }
        return "Opened WhatsApp chat for $display. Tap call icon to connect."
    }

    fun sendSms(recipientQuery: String, message: String, config: AssistantConfig): String {
        val resolved = resolveRelationshipOrContactName(recipientQuery, config)
        val digits = resolved.filter { it.isDigit() || it == '+' }
        val (name, number) = if (digits.length >= 7) resolved to digits
        else findContactNumber(resolved) ?: return "Couldn't find $resolved in contacts."

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
            val sent = runCatching {
                val smsMgr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault()
                }
                smsMgr?.sendTextMessage(number, null, message, null, null)
            }.isSuccess
            if (sent) return "Sent SMS \"$message\" to $name."
        }
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number")).apply {
            putExtra("sms_body", message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (runCatching { context.startActivity(intent) }.isSuccess) {
            "Prepared SMS to $name: \"$message\"."
        } else "Could not open SMS app."
    }

    fun lookupContactDetails(nameQuery: String, config: AssistantConfig): String {
        val resolved = resolveRelationshipOrContactName(nameQuery, config)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return "Contacts permission is needed to look up $resolved."
        }
        val phone = findContactNumber(resolved)
        var email: String? = null
        var birthday: String? = null
        var address: String? = null

        runCatching {
            val uri = ContactsContract.Data.CONTENT_URI
            val proj = arrayOf(
                ContactsContract.Data.MIMETYPE,
                ContactsContract.Data.DATA1,
                ContactsContract.Data.DATA2,
                ContactsContract.Contacts.DISPLAY_NAME
            )
            context.contentResolver.query(
                uri, proj,
                "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ?",
                arrayOf("%$resolved%"),
                null
            )?.use { c ->
                while (c.moveToNext()) {
                    val mime = c.getString(0) ?: continue
                    val data1 = c.getString(1) ?: continue
                    when (mime) {
                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> if (email == null) email = data1
                        ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE -> if (address == null) address = data1
                        ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE -> {
                            val type = c.getInt(2)
                            if (type == ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY && birthday == null) {
                                birthday = data1
                            }
                        }
                    }
                }
            }
        }
        val parts = buildList {
            phone?.let { add("Phone: ${it.second}") }
            email?.let { add("Email: $it") }
            birthday?.let { add("Birthday: $it") }
            address?.let { add("Address: $it") }
        }
        return if (parts.isEmpty()) "I couldn't find contact details for $resolved."
        else "${phone?.first ?: resolved} — ${parts.joinToString(", ")}."
    }

    // ---- Calendar (Read / Conflict Check / Create) ----

    fun getCalendarEventsSummary(forTomorrow: Boolean = false): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return "Enable Calendar permission in Apps & Setup to check your schedule."
        }
        val calStart = Calendar.getInstance().apply {
            if (forTomorrow) add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }
        val calEnd = (calStart.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, 1)
        }
        val events = queryCalendarRange(calStart.timeInMillis, calEnd.timeInMillis)
        val dayWord = if (forTomorrow) "tomorrow" else "today"
        if (events.isEmpty()) return "Your calendar is clear $dayWord."
        val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        return "Schedule $dayWord: " + events.take(6).joinToString(". ") { (title, start) ->
            "$title at ${fmt.format(Date(start))}"
        }
    }

    fun checkCalendarAvailability(hour24: Int, minute: Int, isTomorrow: Boolean = false): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return "Enable Calendar permission first to check conflicts."
        }
        val target = Calendar.getInstance().apply {
            if (isTomorrow) add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, hour24); set(Calendar.MINUTE, minute); set(Calendar.SECOND, 0)
        }
        val tStart = target.timeInMillis
        val tEnd = tStart + 3600_000L
        val hits = queryCalendarRange(tStart - 1800_000L, tEnd)
        return if (hits.isEmpty()) {
            "Yes, you are free around %02d:%02d.".format(hour24, minute)
        } else {
            "Conflict found: you have ${hits.first().first} scheduled around then."
        }
    }

    fun scheduleCalendarEvent(title: String, hour24: Int, minute: Int, isTomorrow: Boolean = false): String {
        val cal = Calendar.getInstance().apply {
            if (isTomorrow) add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, hour24); set(Calendar.MINUTE, minute); set(Calendar.SECOND, 0)
        }
        val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
            putExtra(CalendarContract.Events.TITLE, title.trim().ifBlank { "New Event" })
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, cal.timeInMillis)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, cal.timeInMillis + 3600_000L)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (runCatching { context.startActivity(intent) }.isSuccess) {
            "Opening Calendar to save \"$title\" at %02d:%02d.".format(hour24, minute)
        } else "Could not open Calendar app."
    }

    private fun queryCalendarRange(startMs: Long, endMs: Long): List<Pair<String, Long>> {
        val out = mutableListOf<Pair<String, Long>>()
        runCatching {
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, startMs)
            ContentUris.appendId(builder, endMs)
            context.contentResolver.query(
                builder.build(),
                arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN),
                null, null, "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val title = c.getString(0) ?: "Event"
                    val begin = c.getLong(1)
                    out.add(title to begin)
                }
            }
        }
        return out
    }

    // ---- Downloads & WhatsApp Share ----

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

    fun readLatestNotifications(emailsOnly: Boolean = false, messagesOnly: Boolean = false): String {
        if (!AssistantNotificationService.isConnected) {
            return "Notification Access is not enabled yet. Enable it in Apps & Setup so I can read notifications and SMS alerts."
        }
        val items = when {
            emailsOnly -> AssistantNotificationService.getRecentEmails(6)
            messagesOnly -> AssistantNotificationService.getRecentMessages(6)
            else -> AssistantNotificationService.getRecent(6)
        }
        if (items.isEmpty()) {
            return when {
                emailsOnly -> "You have no recent unread emails."
                messagesOnly -> "You have no recent unread messages."
                else -> "You have no recent unread notifications."
            }
        }
        return items.joinToString(". ") { "${it.title}: ${it.text}" }
    }

    fun getLatestOtpCode(): String? = AssistantNotificationService.getLatestOtp()

    // ---- Media, Playback, Song Recognition, Gallery & Third-Party Deep Intents ----

    fun dispatchMediaControl(cmd: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val keyCode = when (cmd) {
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            "forward" -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
            "rewind" -> KeyEvent.KEYCODE_MEDIA_REWIND
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return "Media $cmd triggered."
    }

    fun playMusicFromSearch(query: String): String {
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            putExtra(SearchManager.QUERY, query.trim())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (runCatching { context.startActivity(intent) }.isSuccess) {
            "Playing $query."
        } else {
            webSearch("play $query song")
        }
    }

    fun identifySongNearby(): String {
        val shazam = context.packageManager.getLaunchIntentForPackage("com.shazam.android")
        if (shazam != null) {
            shazam.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(shazam)
            return "Opening Shazam to identify the song playing nearby."
        }
        val googleSound = Intent("com.google.android.googlequicksearchbox.MUSIC_SEARCH").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(googleSound) }.isSuccess) {
            return "Listening to identify the song playing nearby."
        }
        return "Install Shazam or enable Google App Song Search to identify nearby songs."
    }

    fun searchGalleryPhotoAndOpen(keyword: String): String {
        val clean = keyword.trim()
        val hasPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        if (!hasPerm) return "Grant Photos permission in Apps & Setup so I can search your gallery."

        runCatching {
            val proj = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                proj,
                null, null,
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val name = c.getString(1) ?: ""
                    val bucket = c.getString(2) ?: ""
                    if (clean.isBlank() || name.contains(clean, true) || bucket.contains(clean, true)) {
                        val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                        val view = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, "image/*")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(view)
                        return "Opening matching photo $name from $bucket."
                    }
                }
            }
        }
        return "I couldn't find a photo named \"$clean\". Try asking to scan albums for documents or Aadhaar."
    }

    fun openCamera(mode: String = "photo"): String {
        val intent = when (mode) {
            "video" -> Intent(MediaStore.ACTION_VIDEO_CAPTURE)
            "selfie" -> Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra("android.intent.extras.CAMERA_FACING", 1)
                putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
                putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
            }
            else -> Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        return if (runCatching { context.startActivity(intent) }.isSuccess) {
            "Opening Camera in $mode mode."
        } else {
            openAppByName("camera").second
        }
    }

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

    // ---- Navigation, Location & Parked Car GPS ----

    @SuppressLint("MissingPermission")
    private fun getLastLocation(): Location? {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        return providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
    }

    fun saveParkedCarPin(config: AssistantConfig): String {
        val loc = getLastLocation()
            ?: return "Enable Location permission first so I can save your parked car GPS pin."
        config.saveParkedLocation(loc.latitude, loc.longitude, "Saved parked location")
        return "Saved your parked car location right here!"
    }

    fun findParkedCar(config: AssistantConfig): String {
        val pin = config.getParkedLocation()
            ?: return "No parked car pin saved yet. Say 'I parked here' next time you park!"
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${pin.first},${pin.second}&mode=w"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { context.startActivity(nav) }.isSuccess) {
            "Starting walking directions back to your parked car."
        } else {
            "Your parked car is at ${pin.first}, ${pin.second}."
        }
    }

    fun getCurrentLocationShareLink(): String? {
        val loc = getLastLocation() ?: return null
        return "https://maps.google.com/?q=${loc.latitude},${loc.longitude}"
    }

    fun navigateTo(place: String, mode: String = "d"): String {
        val url = if (mode == "transit") {
            "https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(place.trim())}&travelmode=transit"
        } else {
            "google.navigation:q=${Uri.encode(place.trim())}&mode=$mode"
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { context.startActivity(intent) }.isSuccess) {
            "Starting ${when (mode) { "w" -> "walking"; "b" -> "cycling"; "transit" -> "transit"; else -> "driving" }} directions to $place."
        } else {
            webSearch("directions to $place")
        }
    }

    // ---- Hardware, Brightness, Flashlight, Volume, DND, Alarms, Device Specs ----

    fun setFlashlight(enabled: Boolean, strengthPercent: Int? = null): Pair<Boolean, String> {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: cm.cameraIdList.firstOrNull() ?: return false to "No camera flash found."

            if (enabled && strengthPercent != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val maxLevel = cm.getCameraCharacteristics(cameraId)
                    .get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
                if (maxLevel > 1) {
                    val lvl = ((strengthPercent.coerceIn(10, 100) / 100f) * maxLevel).toInt().coerceIn(1, maxLevel)
                    cm.turnOnTorchWithStrengthLevel(cameraId, lvl)
                    return true to "Flashlight set to $strengthPercent% intensity."
                }
            }
            cm.setTorchMode(cameraId, enabled)
            true to if (enabled) "Flashlight turned on." else "Flashlight turned off."
        } catch (e: Exception) {
            false to "Could not toggle flashlight: ${e.message}"
        }
    }

    fun setBrightnessPercent(percent: Int): String {
        val pct = percent.coerceIn(5, 100)
        if (!Settings.System.canWrite(context)) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return "Please toggle 'Allow modify system settings' once so I can adjust screen brightness by voice."
        }
        return runCatching {
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            val val255 = ((pct / 100f) * 255).toInt().coerceIn(10, 255)
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, val255)
            "Screen brightness set to $pct%."
        }.getOrElse { "Could not adjust brightness." }
    }

    fun setVolumePercent(percent: Int): String {
        val pct = percent.coerceIn(0, 100)
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val target = ((pct / 100f) * max).toInt().coerceIn(0, max)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
        return "Volume set to $pct%."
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

    fun setDoNotDisturb(enabled: Boolean): String {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return "Enable Do Not Disturb access once in settings so I can control Focus modes."
        }
        nm.setInterruptionFilter(
            if (enabled) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
        )
        return if (enabled) "Do Not Disturb Focus mode turned on." else "Do Not Disturb turned off."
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

    fun dismissOrShowAlarms(dismiss: Boolean): String {
        val action = if (dismiss) AlarmClock.ACTION_DISMISS_ALARM else AlarmClock.ACTION_SHOW_ALARMS
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { context.startActivity(intent) }.isSuccess) {
            if (dismiss) "Opening alarms to dismiss." else "Showing your alarms."
        } else "Could not open Clock app."
    }

    fun getStorageAndDeviceInfo(): String {
        val stat = StatFs(Environment.getDataDirectory().path)
        val freeGb = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
        val totalGb = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
        return "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}. Storage: ${"%.1f".format(freeGb)} GB free out of ${"%.1f".format(totalGb)} GB."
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

    fun callContactOrNumber(target: String, config: AssistantConfig? = null): Pair<Boolean, String> {
        val resolved = if (config != null) resolveRelationshipOrContactName(target, config) else target
        val digits = resolved.filter { it.isDigit() || it == '+' }
        val (displayName, number) = if (digits.length >= 3) {
            resolved to digits
        } else {
            findContactNumber(resolved) ?: return false to "I couldn't find $resolved in your contacts."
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

    fun getBatteryPercent(): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager
        val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (pct in 0..100) "Battery is at $pct percent." else "Battery status unavailable."
    }

    fun getCurrentTimeAndDate(): String {
        val fmt = SimpleDateFormat("h:mm a, EEEE d MMMM", Locale.getDefault())
        return "It is ${fmt.format(Date())}."
    }

    fun accessibility(): AssistantAccessibilityService? = AssistantAccessibilityService.instance
}
