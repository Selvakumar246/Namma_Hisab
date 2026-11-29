package com.nammahisab.nammahisab.voice

import java.util.Locale

enum class VoiceState {
    IDLE,
    STANDBY,
    CAPTURING_COMMAND,
    AWAITING_CLARIFICATION,
    VERIFYING_SPEAKER,
    TRANSCRIBING,
    PROCESSING,
    SPEAKING_TTS
}

/**
 * Pure state machine and text utilities for mandatory wake-word activation.
 */
class WakeWordStateMachine(
    private val overlapCooldownMs: Long = 1500L,
    val commandTimeoutMs: Long = 6000L
) {
    var state: VoiceState = VoiceState.IDLE
        private set

    var isTtsPlaying: Boolean = false
        private set

    var isClarificationActive: Boolean = false
        private set

    private var lastWakeWordTimestampMs: Long = 0L

    fun startShift() {
        state = VoiceState.STANDBY
        isClarificationActive = false
        isTtsPlaying = false
    }

    fun stopShift() {
        state = VoiceState.IDLE
        isClarificationActive = false
        isTtsPlaying = false
    }

    fun isPermittedWakePhrase(keyword: String): Boolean {
        val normalized = keyword.trim().removePrefix("@").replace('_', ' ').lowercase(Locale.ROOT)
        return normalized == "hey hisab" || normalized == "hisab" || normalized == "hello hisab"
    }

    /**
     * Returns true if the wake word should trigger command capture.
     * Enforces:
     * - Only permitted phrases ("Hey Hisab", "Hisab")
     * - Disabled during TTS playback
     * - Only active in STANDBY
     * - Cooldown to prevent overlapping "Hey Hisab" + "Hisab" duplicate triggers
     */
    fun onWakeWordDetected(keyword: String, nowMs: Long): Boolean {
        if (isTtsPlaying) return false
        if (state != VoiceState.STANDBY) return false
        if (!isPermittedWakePhrase(keyword)) return false
        if (lastWakeWordTimestampMs > 0L && nowMs - lastWakeWordTimestampMs < overlapCooldownMs) return false

        lastWakeWordTimestampMs = nowMs
        state = VoiceState.CAPTURING_COMMAND
        return true
    }

    fun onClarificationPrompted() {
        isClarificationActive = true
        state = VoiceState.AWAITING_CLARIFICATION
    }

    fun onClarificationSpeechStarted(): Boolean {
        if (isTtsPlaying || !isClarificationActive) return false
        if (state != VoiceState.AWAITING_CLARIFICATION) return false
        state = VoiceState.CAPTURING_COMMAND
        return true
    }

    fun onDirectSpeechStarted(): Boolean {
        if (isTtsPlaying) return false
        if (state != VoiceState.STANDBY) return false
        state = VoiceState.CAPTURING_COMMAND
        return true
    }

    fun onCommandCaptured() {
        if (state == VoiceState.CAPTURING_COMMAND) {
            state = VoiceState.VERIFYING_SPEAKER
        }
    }

    fun onCommandTimeout() {
        if (state == VoiceState.CAPTURING_COMMAND || state == VoiceState.AWAITING_CLARIFICATION) {
            isClarificationActive = false
            state = VoiceState.STANDBY
        }
    }

    fun onSpeakerRejectedSilently() {
        isClarificationActive = false
        state = VoiceState.STANDBY
    }

    fun onSpeakerVerified() {
        if (state == VoiceState.VERIFYING_SPEAKER) {
            state = VoiceState.TRANSCRIBING
        }
    }

    fun onTranscriptionComplete() {
        if (state == VoiceState.TRANSCRIBING) {
            state = VoiceState.PROCESSING
        }
    }

    fun onTtsStarted() {
        isTtsPlaying = true
        state = VoiceState.SPEAKING_TTS
    }

    fun beginCommandCaptureAfterPrompt() {
        isTtsPlaying = false
        isClarificationActive = false
        state = VoiceState.CAPTURING_COMMAND
    }

    fun onTtsFinished(awaitingClarification: Boolean = false) {
        isTtsPlaying = false
        if (awaitingClarification) {
            isClarificationActive = true
            state = VoiceState.AWAITING_CLARIFICATION
        } else {
            isClarificationActive = false
            state = VoiceState.STANDBY
        }
    }

    fun returnToStandby() {
        isTtsPlaying = false
        isClarificationActive = false
        state = VoiceState.STANDBY
    }

    companion object {
        private val WAKE_PHRASE_REGEX = Regex(
            pattern = """^\s*(?:(?:hey|hi|hello)[\s,.:;!?-]+hisaa?b|hisaa?b)[\s,.:;!?-]*""",
            option = RegexOption.IGNORE_CASE
        )

        /**
         * Strips the leading activation phrase ("Hey Hisab" or "Hisab") from
         * transcribed transaction text, preserving continuous sentences such as
         * "Hey Hisab, two tea, thirty rupees cash" -> "two tea, thirty rupees cash".
         */
        fun stripActivationPhrase(text: String): String {
            return WAKE_PHRASE_REGEX.replace(text, "").trim()
        }
    }
}
