package com.nammahisab.nammahisab.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordStateMachineTest {
    @Test
    fun onlyPermittedWakePhrasesTrigger() {
        val sm = WakeWordStateMachine()
        sm.startShift()
        assertFalse(sm.onWakeWordDetected("Alexa", 1000L))
        assertTrue(sm.onWakeWordDetected("Hey Hisab", 2000L))
        assertEquals(VoiceState.CAPTURING_COMMAND, sm.state)
        sm.returnToStandby()
        assertTrue(sm.onWakeWordDetected("Hello Hisab", 5000L))
        assertEquals(VoiceState.CAPTURING_COMMAND, sm.state)
    }

    @Test
    fun preventsOverlappingHeyHisabAndHisabDuplicates() {
        val sm = WakeWordStateMachine(overlapCooldownMs = 1500L)
        sm.startShift()
        assertTrue(sm.onWakeWordDetected("Hey Hisab", 1000L))
        sm.returnToStandby()
        // Within 1500ms cooldown -> must be ignored
        assertFalse(sm.onWakeWordDetected("Hisab", 1800L))
        // After cooldown -> allowed
        assertTrue(sm.onWakeWordDetected("Hisab", 3000L))
    }

    @Test
    fun disablesWakeWordDuringTtsPlayback() {
        val sm = WakeWordStateMachine()
        sm.startShift()
        sm.onTtsStarted()
        assertFalse(sm.onWakeWordDetected("Hey Hisab", 5000L))
        sm.onTtsFinished(awaitingClarification = false)
        assertEquals(VoiceState.STANDBY, sm.state)
        assertTrue(sm.onWakeWordDetected("Hisab", 6000L))
    }

    @Test
    fun returnsToStandbyOnCommandTimeout() {
        val sm = WakeWordStateMachine()
        sm.startShift()
        assertTrue(sm.onWakeWordDetected("Hisab", 1000L))
        sm.onCommandTimeout()
        assertEquals(VoiceState.STANDBY, sm.state)
    }

    @Test
    fun acceptsClarificationFollowUpWithoutWakeWord() {
        val sm = WakeWordStateMachine()
        sm.startShift()
        sm.onTtsStarted()
        sm.onTtsFinished(awaitingClarification = true)
        assertEquals(VoiceState.AWAITING_CLARIFICATION, sm.state)
        assertTrue(sm.onClarificationSpeechStarted())
        assertEquals(VoiceState.CAPTURING_COMMAND, sm.state)
    }

    @Test
    fun stripsActivationPhraseFromContinuousSentence() {
        assertEquals(
            "two tea, thirty rupees cash",
            WakeWordStateMachine.stripActivationPhrase("Hey Hisab, two tea, thirty rupees cash")
        )
        assertEquals(
            "one coffee twenty rupees",
            WakeWordStateMachine.stripActivationPhrase("Hisab. one coffee twenty rupees")
        )
        assertEquals("", WakeWordStateMachine.stripActivationPhrase("Hello, Hisab."))
        assertEquals("2 coffee cash", WakeWordStateMachine.stripActivationPhrase("Hello, Hisab, 2 coffee cash"))
    }

    @Test
    fun preRollBufferPreservesLatestSamples() {
        val buf = PreRollAudioBuffer(capacitySamples = 4)
        buf.write(floatArrayOf(1f, 2f, 3f))
        buf.write(floatArrayOf(4f, 5f, 6f))
        assertArrayEquals(floatArrayOf(3f, 4f, 5f, 6f), buf.snapshot(), 0.0001f)
    }

    @Test
    fun resumesCommandCaptureImmediatelyAfterPromptTts() {
        val sm = WakeWordStateMachine()
        sm.startShift()
        assertTrue(sm.onWakeWordDetected("Hey Hisab", 2000L))
        sm.onTtsStarted()
        assertTrue(sm.isTtsPlaying)
        sm.beginCommandCaptureAfterPrompt()
        assertFalse(sm.isTtsPlaying)
        assertEquals(VoiceState.CAPTURING_COMMAND, sm.state)
    }

    @Test
    fun foregroundDirectSpeechStartsCaptureFromStandby() {
        val sm = WakeWordStateMachine()
        sm.startShift()
        assertTrue(sm.onDirectSpeechStarted())
        assertEquals(VoiceState.CAPTURING_COMMAND, sm.state)
        sm.onTtsStarted()
        assertFalse(sm.onDirectSpeechStarted())
    }
}
