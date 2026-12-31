package com.jarvis.assistant.control

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import com.jarvis.assistant.data.AssistantConfig
import com.jarvis.assistant.voice.SoundEffects
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sin
import kotlin.random.Random

/**
 * Siri Organization & Ambient Engine:
 * - Multiple simultaneous named countdown timers ("pasta timer", "laundry timer")
 * - Time-based, Messaging-based ("remind me when texting Rahul..."), and Location-tagged reminders
 * - Notes & Journal + Shared Lists (Groceries, To-Do, Shopping)
 * - Delayed Smart Actions ("turn off torch in 10 minutes")
 * - Procedural 100% offline Ambient Sounds (Rain, Ocean, White Noise)
 */
class SiriOrganizationManager(
    private val context: Context,
    private val config: AssistantConfig
) {
    data class NamedTimer(val name: String, val endAtMs: Long, var job: Job)
    data class SmartReminder(
        val id: String,
        val text: String,
        val triggerAtMs: Long = 0L,
        val triggerOnContact: String = "",
        val triggerOnPlace: String = "",
        val done: Boolean = false
    )

    companion object {
        private val activeTimers = ConcurrentHashMap<String, NamedTimer>()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        @Volatile private var ambientThread: Thread? = null
        @Volatile private var ambientPlaying = false
    }

    fun startNamedTimer(label: String, durationSeconds: Long, onFinishAlert: ((String) -> Unit)? = null): String {
        val cleanName = label.trim().ifBlank { "Timer ${activeTimers.size + 1}" }
        val key = cleanName.lowercase()
        activeTimers[key]?.job?.cancel()

        val endAt = System.currentTimeMillis() + durationSeconds * 1000L
        val job = scope.launch {
            delay(durationSeconds * 1000L)
            activeTimers.remove(key)
            SoundEffects.playDoneChime()
            onFinishAlert?.invoke("$cleanName timer finished!")
        }
        activeTimers[key] = NamedTimer(cleanName, endAt, job)
        return "Started $cleanName for ${formatDuration(durationSeconds)}."
    }

    fun getTimersStatus(): String {
        val now = System.currentTimeMillis()
        val live = activeTimers.values.filter { it.endAtMs > now }
        if (live.isEmpty()) return "You have no active timers right now."
        return live.joinToString(". ") {
            val remSec = ((it.endAtMs - now) / 1000L).coerceAtLeast(1)
            "${it.name}: ${formatDuration(remSec)} left"
        }
    }

    fun cancelAllTimers(): String {
        val count = activeTimers.size
        activeTimers.values.forEach { it.job.cancel() }
        activeTimers.clear()
        return if (count > 0) "Cancelled $count timer(s)." else "No active timers to cancel."
    }

    private fun formatDuration(sec: Long): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return buildList {
            if (h > 0) add("$h hr")
            if (m > 0) add("$m min")
            if (s > 0 || isEmpty()) add("$s sec")
        }.joinToString(" ")
    }

    fun parseDurationSeconds(lower: String): Long? {
        val m = Regex("""(\d+)\s*(hour|hours|hr|hrs|minute|minutes|min|mins|second|seconds|sec|secs)""").find(lower)
            ?: return null
        val n = m.groupValues[1].toLongOrNull() ?: return null
        val unit = m.groupValues[2]
        return when {
            unit.startsWith("h") -> n * 3600L
            unit.startsWith("m") -> n * 60L
            else -> n
        }
    }

    fun addReminder(
        text: String,
        delaySeconds: Long? = null,
        onContact: String = "",
        onPlace: String = "",
        onDueSpeak: ((String) -> Unit)? = null
    ): String {
        val list = loadReminders().toMutableList()
        val dueAt = if (delaySeconds != null && delaySeconds > 0) System.currentTimeMillis() + delaySeconds * 1000L else 0L
        val item = SmartReminder(
            id = "rem_${System.currentTimeMillis()}",
            text = text.trim(),
            triggerAtMs = dueAt,
            triggerOnContact = onContact.trim().lowercase(),
            triggerOnPlace = onPlace.trim().lowercase()
        )
        list.add(item)
        saveReminders(list)

        if (dueAt > 0 && delaySeconds != null) {
            scope.launch {
                delay(delaySeconds * 1000L)
                SoundEffects.playDoneChime()
                onDueSpeak?.invoke("Reminder: ${item.text}")
            }
            val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
            return "Reminder set for ${fmt.format(Date(dueAt))}: ${item.text}"
        }
        if (item.triggerOnContact.isNotBlank()) {
            return "Got it! I'll remind you to \"${item.text}\" next time you message ${item.triggerOnContact}."
        }
        if (item.triggerOnPlace.isNotBlank()) {
            return "Location reminder saved for ${item.triggerOnPlace}: ${item.text}"
        }
        return "Reminder added: ${item.text}"
    }

    fun popContactReminders(contactName: String): List<String> {
        val clean = contactName.lowercase().trim()
        val all = loadReminders()
        val hits = all.filter { !it.done && it.triggerOnContact.isNotBlank() && clean.contains(it.triggerOnContact) }
        if (hits.isNotEmpty()) {
            val updated = all.map { if (hits.contains(it)) it.copy(done = true) else it }
            saveReminders(updated)
        }
        return hits.map { it.text }
    }

    fun listRemindersSummary(): String {
        val active = loadReminders().filter { !it.done }
        if (active.isEmpty()) return "You have no pending reminders."
        return active.takeLast(6).joinToString(". ") {
            when {
                it.triggerOnContact.isNotBlank() -> "When messaging ${it.triggerOnContact}: ${it.text}"
                it.triggerOnPlace.isNotBlank() -> "At ${it.triggerOnPlace}: ${it.text}"
                else -> it.text
            }
        }
    }

    fun clearAllReminders(): String {
        config.saveRemindersJson("[]")
        return "Cleared all reminders."
    }

    private fun loadReminders(): List<SmartReminder> {
        return runCatching {
            val arr = JSONArray(config.getRemindersJson())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        SmartReminder(
                            id = o.optString("id"),
                            text = o.optString("text"),
                            triggerAtMs = o.optLong("due", 0L),
                            triggerOnContact = o.optString("contact"),
                            triggerOnPlace = o.optString("place"),
                            done = o.optBoolean("done", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveReminders(list: List<SmartReminder>) {
        val arr = JSONArray()
        list.takeLast(40).forEach {
            arr.put(JSONObject().apply {
                put("id", it.id)
                put("text", it.text)
                put("due", it.triggerAtMs)
                put("contact", it.triggerOnContact)
                put("place", it.triggerOnPlace)
                put("done", it.done)
            })
        }
        config.saveRemindersJson(arr.toString())
    }

    fun scheduleDelayedAction(delaySec: Long, description: String, action: suspend () -> Unit): String {
        scope.launch {
            delay(delaySec * 1000L)
            Handler(Looper.getMainLooper()).post {
                scope.launch { runCatching { action() } }
            }
        }
        return "Scheduled \"$description\" in ${formatDuration(delaySec)}."
    }

    /**
     * 100% offline procedural calming audio generator (rain / ocean / white noise).
     */
    fun startAmbientSound(kind: String): String {
        stopAmbientSound()
        ambientPlaying = true
        val mode = when {
            kind.contains("ocean") || kind.contains("wave") -> "ocean"
            kind.contains("white") -> "white"
            else -> "rain"
        }
        ambientThread = Thread {
            val rate = 16000
            val bufBytes = AudioTrack.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull() ?: return@Thread

            runCatching {
                track.play()
                val buf = ShortArray(bufBytes / 2)
                var pink = 0.0
                var phase = 0.0
                while (ambientPlaying) {
                    for (i in buf.indices) {
                        val white = (Random.nextDouble() * 2.0 - 1.0)
                        pink = pink * 0.92 + white * 0.08
                        val sample = when (mode) {
                            "ocean" -> {
                                phase += 0.00018
                                val wave = (sin(phase) * 0.5 + 0.55)
                                (pink * 4800.0 * wave).toInt()
                            }
                            "white" -> (white * 1800.0).toInt()
                            else -> ((pink * 3600.0) + (white * 550.0)).toInt()
                        }
                        buf[i] = sample.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    }
                    track.write(buf, 0, buf.size)
                }
            }
            runCatching { track.stop(); track.release() }
        }.apply {
            isDaemon = true
            start()
        }
        return "Playing calming $mode sound. Say 'stop ambient sound' anytime."
    }

    fun stopAmbientSound(): String {
        val was = ambientPlaying
        ambientPlaying = false
        ambientThread = null
        return if (was) "Stopped ambient sound." else "No ambient sound is playing."
    }
}
