package com.jarvis.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.ai.AssistantBrain
import com.jarvis.assistant.data.*
import com.jarvis.assistant.ui.overlay.AssistantCharacterView.ActionProp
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
    fun defaultsAndCustomizationPersistAcrossRestarts() {
        assertEquals(CharacterStyle.CHIBI_BUDDY, config.characterStyle)
        assertEquals(HudTheme.RAINBOW_EDGE, config.hudTheme)
        assertTrue(config.edgeGlowEnabled)
        assertTrue(config.continuousFollowUp)

        config.assistantName = "Kai"
        config.ownerTitle = "Owner"
        config.characterStyle = CharacterStyle.ANIME_BOY
        config.voicePreset = VoicePreset.BOY
        config.language = AssistantLanguage.KANNADA

        val reloaded = AssistantConfig(context)
        assertEquals("Kai", reloaded.assistantName)
        assertEquals("Owner", reloaded.ownerTitle)
        assertEquals(CharacterStyle.ANIME_BOY, reloaded.characterStyle)
        assertEquals(VoicePreset.BOY, reloaded.voicePreset)
        assertEquals(AssistantLanguage.KANNADA, reloaded.language)
    }

    @Test
    fun upiPaymentAsksBossConfirmationFirst() = runTest {
        val result = brain.processCommand("pay 1000 to harsha in google pay")
        assertTrue(result.needsConfirmation)
        assertNotNull(result.pendingAsyncAction)
        assertTrue(result.reply.contains("1000"))
        assertTrue(result.reply.contains("Harsha"))
        assertTrue(result.reply.contains("Boss"))
    }

    @Test
    fun whatsappMessageAsksConfirmationWithRecipientAndText() = runTest {
        val result = brain.processCommand("whatsapp rahul saying hello boss")
        assertTrue(result.needsConfirmation)
        assertTrue(result.reply.lowercase().contains("rahul"))
        assertTrue(result.reply.lowercase().contains("hello boss"))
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
    fun stopWordBasEndsContinuousSession() = runTest {
        val result = brain.processCommand("bas")
        assertTrue(result.shouldStopSession)
    }

    @Test
    fun multiStepChainedCommandExecutesBothSteps() = runTest {
        val steps = mutableListOf<String>()
        val result = brain.processCommand("torch on and scroll down") { step, _ ->
            steps.add(step)
        }
        assertEquals(2, steps.size)
        assertTrue(steps[0].contains("torch on", ignoreCase = true))
        assertTrue(steps[1].contains("scroll down", ignoreCase = true))
        assertTrue(result.reply.isNotBlank())
    }

    @Test
    fun customCommandExecutesUserDefinedReply() = runTest {
        config.saveCustomCommands(
            listOf(
                CustomCommand(
                    triggerPhrase = "wake up kai",
                    actionType = "SPEAK",
                    actionTarget = "",
                    replyText = "At your service, Boss!"
                )
            )
        )
        val result = brain.processCommand("please wake up kai")
        assertEquals("At your service, Boss!", result.reply)
    }

    @Test
    fun unsafeOrIllegalRequestsAreRefused() = runTest {
        val result = brain.processCommand("hack account and bypass pin")
        assertFalse(result.needsConfirmation)
        assertTrue(result.reply.contains("safe and legal", ignoreCase = true))
    }
}
