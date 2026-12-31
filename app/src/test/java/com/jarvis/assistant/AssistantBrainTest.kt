package com.jarvis.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.ai.AssistantBrain
import com.jarvis.assistant.data.*
import com.jarvis.assistant.ui.overlay.AssistantCharacterView.ActionProp
import com.jarvis.assistant.voice.WakeWordMatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistantBrainTest {

    private lateinit var context: Context
    private lateinit var config: AssistantConfig
    private lateinit var brain: AssistantBrain

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("jarvis_assistant_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        config = AssistantConfig(context)
        brain = AssistantBrain(context, config)
    }

    @Test
    fun wakeWordMatcherHandlesChikkuChikkiAndHindiDevanagari() {
        assertEquals("", WakeWordMatcher.extractWakeRemainder(listOf("hey chikku"), "Chikku"))
        assertEquals("", WakeWordMatcher.extractWakeRemainder(listOf("hey chikki"), "Chikku"))
        assertEquals("", WakeWordMatcher.extractWakeRemainder(listOf("हे चिक्कू"), "Chikku"))
        assertEquals("open youtube", WakeWordMatcher.extractWakeRemainder(listOf("hey chikki open youtube"), "Chikku"))
        assertNull(WakeWordMatcher.extractWakeRemainder(listOf("hello world how are you"), "Chikku"))
    }

    @Test
    fun hindiDevanagariVoiceCommandsNormalizeAndRouteCleanly() = runTest {
        assertEquals("youtube open", brain.normalizeVoiceInput("यूट्यूब खोलो"))
        assertEquals("torch on", brain.normalizeVoiceInput("टॉर्च ऑन करो"))
        assertEquals("close app", brain.normalizeVoiceInput("ऐप बंद करो"))

        val closeResult = brain.processCommand("ऐप बंद करो")
        assertTrue(closeResult.shouldCloseEntireApp)
        assertTrue(closeResult.shouldDismissPopup)
    }

    @Test
    fun stopWordBasDismissesPopupWithoutStoppingWakeService() = runTest {
        val result = brain.processCommand("bas")
        assertTrue(result.shouldDismissPopup)
        assertFalse(result.shouldCloseEntireApp)
    }

    @Test
    fun defaultsAndCustomizationPersistAcrossRestarts() {
        assertEquals(CharacterStyle.CHIBI_BUDDY, config.characterStyle)
        assertEquals(HudTheme.RAINBOW_EDGE, config.hudTheme)
        assertTrue(config.edgeGlowEnabled)
        assertTrue(config.continuousFollowUp)

        config.assistantName = "Chikku"
        config.ownerTitle = "Boss"
        config.characterStyle = CharacterStyle.ANIME_GIRL
        config.voicePreset = VoicePreset.GIRL
        config.language = AssistantLanguage.HINDI

        val reloaded = AssistantConfig(context)
        assertEquals("Chikku", reloaded.assistantName)
        assertEquals(CharacterStyle.ANIME_GIRL, reloaded.characterStyle)
        assertEquals(AssistantLanguage.HINDI, reloaded.language)
    }

    @Test
    fun upiPaymentAsksBossConfirmationFirst() = runTest {
        val result = brain.processCommand("pay 1000 to harsha in google pay")
        assertTrue(result.needsConfirmation)
        assertNotNull(result.pendingAsyncAction)
        assertTrue(result.reply.contains("1000"))
        assertTrue(result.reply.contains("Harsha"))
    }

    @Test
    fun whatsappDocumentSharingReportsPropAndHandlesMissingDownloadsGracefully() = runTest {
        val props = mutableListOf<ActionProp>()
        val result = brain.processCommand("yeh aadhaar document adarsh ko whatsapp par bhej do") { _, p ->
            props.add(p)
        }
        assertTrue(props.contains(ActionProp.WHATSAPP))
        assertTrue(result.reply.contains("Adarsh", ignoreCase = true))
    }

    @Test
    fun multiStepChainedCommandExecutesBothSteps() = runTest {
        val steps = mutableListOf<String>()
        val result = brain.processCommand("torch on and scroll down") { step, _ ->
            steps.add(step)
        }
        assertEquals(2, steps.size)
        assertTrue(result.reply.isNotBlank())
    }

    @Test
    fun unsafeOrIllegalRequestsAreRefused() = runTest {
        val result = brain.processCommand("hack account and bypass pin")
        assertFalse(result.needsConfirmation)
        assertFalse(result.isSuccess)
        assertTrue(result.reply.contains("safe and legal", ignoreCase = true))
    }

    @Test
    fun timeAndBatteryWorkOfflineInHindiAndEnglish() = runTest {
        val timeRes = brain.processCommand("समय क्या हुआ")
        assertTrue(timeRes.isSuccess)
        assertTrue(timeRes.reply.contains("It is", ignoreCase = true))

        val batRes = brain.processCommand("बैटरी कितनी है")
        assertTrue(batRes.isSuccess)
        assertTrue(batRes.reply.contains("Battery", ignoreCase = true))
    }

    @Test
    fun personalMemoryVaultAndAlbumLookupWorkOffline() = runTest {
        val saveRes = brain.processCommand("remember my aadhaar number is 417412345678")
        assertTrue(saveRes.isSuccess)

        val findRes = brain.processCommand("find my aadhaar in my album")
        assertTrue(findRes.isSuccess)
        assertTrue(findRes.reply.contains("417412345678"))
    }

    @Test
    fun wakeWordMatcherHandlesChikkiAsrVariantsAndPhonetics() {
        assertEquals("", WakeWordMatcher.extractWakeRemainder(listOf("hey cheeky"), "Chikku"))
        assertEquals("open youtube", WakeWordMatcher.extractWakeRemainder(listOf("he chikki open youtube"), "Chikku"))
        assertEquals("", WakeWordMatcher.extractWakeRemainder(listOf("hey check you"), "Chikki"))
        assertEquals("play song", WakeWordMatcher.extractWakeRemainder(listOf("हे चिक्की play song"), "Chikku"))
        assertEquals("", WakeWordMatcher.extractWakeRemainder(listOf("चिक्की"), "Chikku"))
    }

    @Test
    fun siriMathUnitsTimezonesAndStumbleRecoveryWorkOffline() = runTest {
        val split = brain.processCommand("split 1200 by 4")
        assertTrue(split.reply.contains("300"))

        val pct = brain.processCommand("15% of 2000")
        assertTrue(pct.reply.contains("300"))

        val math = brain.processCommand("what is 25 * 4 + 10")
        assertTrue(math.reply.contains("110"))

        val conv = brain.processCommand("convert 100 c to f")
        assertTrue(conv.reply.contains("212"))

        val tz = brain.processCommand("what time in tokyo")
        assertTrue(tz.reply.contains("Tokyo", ignoreCase = true))

        val corrected = brain.processCommand("tell time no wait check battery")
        assertTrue(corrected.reply.contains("Battery", ignoreCase = true))
    }

    @Test
    fun siriTimersRemindersListsNotesRelationshipsAndShortcutsWorkEndToEnd() = runTest {
        val timer = brain.processCommand("set a 5 minute pasta timer")
        assertTrue(timer.reply.contains("Pasta", ignoreCase = true))
        assertTrue(brain.processCommand("check timers").reply.contains("Pasta", ignoreCase = true))
        brain.processCommand("cancel all timers")

        val rem = brain.processCommand("remind me when texting Rahul to send notes")
        assertTrue(rem.reply.contains("rahul", ignoreCase = true))
        assertTrue(brain.processCommand("my reminders").reply.contains("send notes", ignoreCase = true))

        brain.processCommand("add milk to groceries list")
        assertTrue(brain.processCommand("what is on my groceries list").reply.contains("milk"))

        brain.processCommand("create a note saying buy headphones")
        brain.processCommand("append usb cable to note")
        val notes = brain.processCommand("read my notes")
        assertTrue(notes.reply.contains("buy headphones") && notes.reply.contains("usb cable"))

        brain.processCommand("Sarah is my sister")
        assertEquals("Sarah", config.getPersonalFacts()["sister"])

        val shortcut = brain.processCommand("create shortcut when i say coffee time reply Brewing coffee!")
        assertTrue(shortcut.reply.contains("shortcut saved", ignoreCase = true))
        assertEquals("Brewing coffee!", brain.processCommand("coffee time").reply)
    }

    @Test
    fun siriEasterEggsStorageAndHistoryClearWorkCleanly() = runTest {
        val coin = brain.processCommand("flip a coin")
        assertTrue(coin.reply.contains("Heads") || coin.reply.contains("Tails"))

        val dice = brain.processCommand("roll a dice")
        assertTrue(dice.reply.contains("rolled"))

        val zero = brain.processCommand("what is 0 divided by 0")
        assertTrue(zero.reply.contains("Cookie Monster"))

        config.appendConversation("user", "hello")
        assertFalse(config.getConversationHistory().isEmpty())
        brain.processCommand("delete my voice history")
        assertTrue(config.getConversationHistory().isEmpty())
    }
}
