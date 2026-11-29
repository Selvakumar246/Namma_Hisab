package com.nammahisab.nammahisab.voice

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.nammahisab.nammahisab.pos.ConversationalPosEngine
import com.nammahisab.nammahisab.pos.PosTurnResult
import com.nammahisab.nammahisab.pos.RoomPosRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

object VoiceEventBus {
    private val listeners = CopyOnWriteArrayList<(Map<String, Any?>) -> Unit>()

    fun register(listener: (Map<String, Any?>) -> Unit) {
        listeners.add(listener)
    }

    fun unregister(listener: (Map<String, Any?>) -> Unit) {
        listeners.remove(listener)
    }

    fun emit(event: Map<String, Any?>) {
        for (listener in listeners) {
            listener(event)
        }
    }
}

class WakeWordForegroundService : Service(), TextToSpeech.OnInitListener {
    companion object {
        const val ACTION_START_SHIFT = "com.nammahisab.ACTION_START_SHIFT"
        const val ACTION_STOP_SHIFT = "com.nammahisab.ACTION_STOP_SHIFT"
        const val ACTION_SPEAK_CONFIRMATION = "com.nammahisab.ACTION_SPEAK_CONFIRMATION"
        const val ACTION_SET_CLARIFICATION = "com.nammahisab.ACTION_SET_CLARIFICATION"
        const val ACTION_SET_FOREGROUND_MODE = "com.nammahisab.ACTION_SET_FOREGROUND_MODE"
        const val ACTION_VERIFY_PIN = "com.nammahisab.ACTION_VERIFY_PIN"
        const val ACTION_CANCEL_PIN = "com.nammahisab.ACTION_CANCEL_PIN"
        const val ACTION_SET_LANGUAGE = "com.nammahisab.ACTION_SET_LANGUAGE"

        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_AWAITING_CLARIFICATION = "extra_awaiting_clarification"
        const val EXTRA_FOREGROUND = "extra_foreground"
        const val EXTRA_PIN = "extra_pin"
        const val EXTRA_LANGUAGE = "extra_language"

        val isServiceRunning = AtomicBoolean(false)
        @Volatile
        var appInForeground: Boolean = true

        private const val TAG = "WakeWordService"
        private const val CHANNEL_ID = "nammahisab_voice_shift"
        private const val LOCKSCREEN_CHANNEL_ID = "nammahisab_lockscreen_wake"
        private const val NOTIFICATION_ID = 1001
        private const val LOCKSCREEN_NOTIFICATION_ID = 1002
        private const val SAMPLE_RATE = 16000
        // 96ms = exact 3 x 512 windows for Silero VAD
        private const val CHUNK_SAMPLES = 1536
        private const val SPEECH_RMS_THRESHOLD = 0.005f
        private const val ENDPOINT_SILENCE_MS = 900L
        private const val MAX_COMMAND_MS = 12000L
        private const val POST_TTS_ECHO_TAIL_MS = 280L
        private const val KWS_SILENCE_RESET_CHUNKS = 35
        private const val SESSION_FOLLOWUP_TIMEOUT_MS = 5000L
        private const val QUESTION_TIMEOUT_MS = 9000L
        private const val TELEMETRY_INTERVAL_MS = 120L
        private const val PREFS_NAME = "nammahisab_prefs"
        private const val KEY_LAST_DAILY_GREETING_DAY = "last_daily_greeting_day"
    }

    private lateinit var engine: SherpaEngineManager
    private lateinit var overlayManager: AssistantOverlayManager
    private lateinit var posRepo: RoomPosRepository
    private lateinit var posEngine: ConversationalPosEngine
    private val stateMachine = WakeWordStateMachine(commandTimeoutMs = 8000L)
    // 1.2s pre-roll @ 16kHz
    private val preRollBuffer = PreRollAudioBuffer(capacitySamples = 19200)
    private val isRunning = AtomicBoolean(false)

    private var wakeLock: PowerManager.WakeLock? = null
    private var audioRecord: AudioRecord? = null
    private var automaticGainControl: AutomaticGainControl? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var workerThread: Thread? = null
    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady = false
    @Volatile
    private var ttsSpeakingLockout = false
    private var isAppInForeground: Boolean
        get() = appInForeground
        set(value) {
            appInForeground = value
        }
    @Volatile
    private var activeSurfaceMode = SurfaceMode.NONE
    @Volatile
    private var selectedLanguage = "en"
    @Volatile
    private var clarificationStartMs = 0L
    @Volatile
    private var currentFollowUpTimeoutMs = SESSION_FOLLOWUP_TIMEOUT_MS
    private var pendingClarificationAfterTts = false
    private var lastWakeKeyword = "Hey Hisab"

    private enum class SurfaceMode {
        NONE,
        IN_APP,
        WINDOW_OVERLAY,
        LOCKSCREEN_ACTIVITY
    }

    override fun onCreate() {
        super.onCreate()
        selectedLanguage = getSharedPreferences("nammahisab_prefs", Context.MODE_PRIVATE)
            .getString("asr_language", "en") ?: "en"
        engine = SherpaEngineManager(applicationContext)
        engine.setAsrLanguage(selectedLanguage)
        overlayManager = AssistantOverlayManager(applicationContext)
        tts = TextToSpeech(applicationContext, this)
        createNotificationChannel()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .build()
            )
            tts?.setSpeechRate(0.96f)
            tts?.setPitch(1.04f)
            applyTtsLanguage(selectedLanguage)
            ttsReady = true
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    ttsSpeakingLockout = true
                    stateMachine.onTtsStarted()
                    emitState()
                }

                override fun onDone(utteranceId: String?) {
                    engine.resetKwsStream()
                    preRollBuffer.clear()
                    ttsSpeakingLockout = false
                    val awaiting = pendingClarificationAfterTts
                    pendingClarificationAfterTts = false
                    if (awaiting) {
                        clarificationStartMs = System.currentTimeMillis()
                    }
                    stateMachine.onTtsFinished(awaiting)
                    emitState()
                }

                @Suppress("OVERRIDE_DEPRECATION")
                override fun onError(utteranceId: String?) {
                    engine.resetKwsStream()
                    preRollBuffer.clear()
                    ttsSpeakingLockout = false
                    pendingClarificationAfterTts = false
                    stateMachine.returnToStandby()
                    emitState()
                }
            })
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_SHIFT -> {
                val savedLang = getSharedPreferences("nammahisab_prefs", Context.MODE_PRIVATE)
                    .getString("asr_language", "en") ?: "en"
                val lang = intent.getStringExtra(EXTRA_LANGUAGE) ?: savedLang
                applySelectedLanguage(lang)
                startShift()
            }
            ACTION_SET_LANGUAGE -> {
                val lang = intent.getStringExtra(EXTRA_LANGUAGE) ?: "en"
                applySelectedLanguage(lang)
            }
            ACTION_STOP_SHIFT -> stopShift()
            ACTION_SET_FOREGROUND_MODE -> {
                isAppInForeground = intent.getBooleanExtra(EXTRA_FOREGROUND, true)
                Log.i(TAG, "Dual listening foregroundMode=$isAppInForeground")
            }
            ACTION_VERIFY_PIN -> {
                val pin = intent.getStringExtra(EXTRA_PIN) ?: ""
                Thread { handlePinVerification(pin) }.start()
            }
            ACTION_CANCEL_PIN -> {
                posEngine.clearPendingState()
                dismissAssistantSurface()
                stateMachine.returnToStandby()
                emitState()
            }
            ACTION_SPEAK_CONFIRMATION -> {
                val text = intent.getStringExtra(EXTRA_TEXT) ?: ""
                val awaiting = intent.getBooleanExtra(EXTRA_AWAITING_CLARIFICATION, false)
                speakConfirmation(text, awaiting)
            }
            ACTION_SET_CLARIFICATION -> {
                val awaiting = intent.getBooleanExtra(EXTRA_AWAITING_CLARIFICATION, false)
                if (awaiting) {
                    stateMachine.onClarificationPrompted()
                } else {
                    stateMachine.returnToStandby()
                }
                emitState()
            }
        }
        return START_STICKY
    }

    private fun startShift() {
        if (isRunning.get()) return
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification("Listening for \"Hey Hisab\" or \"Hisab\""),
            fgsType
        )
        acquireWakeLock()
        isRunning.set(true)
        isServiceRunning.set(true)

        workerThread = Thread({
            try {
                if (!::posRepo.isInitialized) {
                    posRepo = RoomPosRepository(applicationContext)
                    posEngine = ConversationalPosEngine(posRepo)
                    posEngine.responseLanguage = selectedLanguage
                }
                if (!engine.initStandbyEngines()) {
                    VoiceEventBus.emit(
                        mapOf(
                            "type" to "mic_error",
                            "message" to (engine.lastError ?: "Models not ready")
                        )
                    )
                    stopShift()
                    return@Thread
                }
                if (!engine.hasOwnerProfile()) {
                    VoiceEventBus.emit(
                        mapOf(
                            "type" to "mic_error",
                            "message" to "Owner voice profile not registered."
                        )
                    )
                    stopShift()
                    return@Thread
                }
                stateMachine.startShift()
                emitState()
                Thread({
                    engine.prewarmWhisper()
                }, "WhisperPrewarm").start()
                audioLoop()
            } catch (t: Throwable) {
                Log.e(TAG, "Shift worker failed", t)
                VoiceEventBus.emit(
                    mapOf("type" to "mic_error", "message" to (t.message ?: "Shift failed"))
                )
                stopShift()
            }
        }, "WakeWordAudioLoop").apply { start() }
    }

    private fun stopShift() {
        isRunning.set(false)
        isServiceRunning.set(false)
        workerThread?.interrupt()
        workerThread = null
        releaseAudioRecord()
        releaseWakeLock()
        dismissAssistantSurface()
        stateMachine.stopShift()
        emitState()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun applySelectedLanguage(lang: String) {
        selectedLanguage = lang
        engine.setAsrLanguage(lang)
        if (::posEngine.isInitialized) {
            posEngine.responseLanguage = lang
        }
        applyTtsLanguage(lang)
    }

    private fun applyTtsLanguage(lang: String) {
        if (!ttsReady && tts == null) return
        val locale = when (lang.lowercase(Locale.ROOT)) {
            // Tanglish uses Latin words so Indian English TTS reads it clearly & naturally
            "ta" -> Locale.Builder().setLanguage("en").setRegion("IN").build()
            "hi" -> Locale.Builder().setLanguage("hi").setRegion("IN").build()
            "kn" -> Locale.Builder().setLanguage("kn").setRegion("IN").build()
            else -> Locale.Builder().setLanguage("en").setRegion("IN").build()
        }
        val res = tts?.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts?.language = Locale.Builder().setLanguage("en").setRegion("IN").build()
        }
    }

    private fun ensureLoudAssistantVolume() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val targetVol = (maxVol * 0.85f).toInt().coerceAtLeast(1)
            if (curVol < targetVol) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
            }
        } catch (_: Throwable) {
        }
    }

    private fun handlePinVerification(pin: String) {
        val result = posEngine.verifyPinAndExecute(pin)
        if (result.dbUpdated) {
            VoiceEventBus.emit(mapOf("type" to "pos_updated", "snapshot" to posRepo.getSnapshot().toMap()))
        }
        updateAssistantSurface(
            status = result.cardTitle,
            transcript = result.cardSubtitle,
            response = result.spokenReply,
            requiresPin = false
        )
        speakConfirmation(result.spokenReply, awaitingClarification = false)
        scheduleSurfaceAutoDismiss(4000L)
    }

    private fun speakConfirmation(text: String, awaitingClarification: Boolean) {
        if (text.isBlank()) {
            stateMachine.onTtsFinished(awaitingClarification)
            emitState()
            return
        }
        pendingClarificationAfterTts = awaitingClarification
        ttsSpeakingLockout = true
        stateMachine.onTtsStarted()
        emitState()
        VoiceEventBus.emit(mapOf("type" to "tts_spoken", "text" to text))
        if (ttsReady) {
            ensureLoudAssistantVolume()
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
            }
            val res = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, UUID.randomUUID().toString())
            if (res != TextToSpeech.SUCCESS) {
                ttsSpeakingLockout = false
                pendingClarificationAfterTts = false
                stateMachine.onTtsFinished(awaitingClarification)
                emitState()
            }
        } else {
            ttsSpeakingLockout = false
            pendingClarificationAfterTts = false
            stateMachine.onTtsFinished(awaitingClarification)
            emitState()
        }
    }

    private fun playAckChime() {
        try {
            ensureLoudAssistantVolume()
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 95)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            Thread.sleep(125L)
            tg.release()
        } catch (_: Throwable) {
        }
    }

    private fun normalizeMicChunk(shortBuf: ShortArray, read: Int): FloatArray {
        val raw = FloatArray(read) { i -> shortBuf[i] / 32768.0f }
        val r = rms(raw)
        if (r in 0.004f..0.06f) {
            val gain = (0.07f / r).coerceIn(1.2f, 3.0f)
            for (i in raw.indices) {
                raw[i] = (raw[i] * gain).coerceIn(-0.98f, 0.98f)
            }
        }
        return raw
    }

    private fun createFarFieldAudioRecord(bufferBytes: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (src in sources) {
            val rec = try {
                AudioRecord(
                    src,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes
                )
            } catch (_: Throwable) {
                null
            }
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                Log.i(TAG, "AudioRecord initialized with source=$src")
                return rec
            }
            try { rec?.release() } catch (_: Throwable) {}
        }
        return null
    }

    private fun audioLoop() {
        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes <= 0) {
            VoiceEventBus.emit(mapOf("type" to "mic_error", "message" to "AudioRecord unavailable"))
            stopShift()
            return
        }
        val bufferBytes = maxOf(minBufBytes, CHUNK_SAMPLES * 2 * 4)
        val record = createFarFieldAudioRecord(bufferBytes)
        if (record == null) {
            VoiceEventBus.emit(mapOf("type" to "mic_error", "message" to "Microphone init failed"))
            stopShift()
            return
        }
        audioRecord = record

        if (AutomaticGainControl.isAvailable()) {
            automaticGainControl = try {
                AutomaticGainControl.create(record.audioSessionId)?.apply { enabled = true }
            } catch (_: Throwable) {
                null
            }
        }
        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = try {
                AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
            } catch (_: Throwable) {
                null
            }
        }

        record.startRecording()
        Log.i(TAG, "Audio loop started (chunk=$CHUNK_SAMPLES, AGC=${automaticGainControl != null}, AEC=${echoCanceler != null})")

        val shortBuf = ShortArray(CHUNK_SAMPLES)
        var lastTelemetryMs = 0L
        var consecutiveFgVad = 0
        var consecutiveFollowUpVad = 0
        var silentChunksSinceKwsSpeech = 0

        while (isRunning.get() && !Thread.currentThread().isInterrupted) {
            val read = record.read(shortBuf, 0, shortBuf.size)
            if (read < 0) {
                VoiceEventBus.emit(mapOf("type" to "mic_error", "message" to "Microphone read error: $read"))
                stopShift()
                return
            }
            if (read == 0) continue

            if (stateMachine.isTtsPlaying || ttsSpeakingLockout) {
                consecutiveFgVad = 0
                consecutiveFollowUpVad = 0
                continue
            }

            // Strict PCM 16-bit normalization with gentle soft-speech boost
            val floatBuf = normalizeMicChunk(shortBuf, read)
            val chunkRms = rms(floatBuf)
            val vadActive = chunkRms > SPEECH_RMS_THRESHOLD && engine.isLiveSpeechDetected(floatBuf)

            val now = System.currentTimeMillis()
            if (now - lastTelemetryMs >= TELEMETRY_INTERVAL_MS) {
                lastTelemetryMs = now
                val level = (chunkRms * 12f).coerceIn(0f, 1f)
                overlayManager.updateWaveLevel(level)
                VoiceEventBus.emit(
                    mapOf(
                        "type" to "mic_telemetry",
                        "level" to level,
                        "rms" to chunkRms.toDouble(),
                        "vadActive" to vadActive,
                        "foregroundMode" to isAppInForeground
                    )
                )
            }

            if (stateMachine.state == VoiceState.STANDBY) {
                preRollBuffer.write(floatBuf)
                val rawKeyword = engine.feedKws(floatBuf)
                val keyword = rawKeyword?.removePrefix("@")?.replace('_', ' ')?.trim()
                if (keyword != null && stateMachine.onWakeWordDetected(keyword, now)) {
                    Log.i(TAG, "Wake word detected (KWS): $keyword")
                    lastWakeKeyword = keyword
                    consecutiveFgVad = 0
                    emitState()
                    VoiceEventBus.emit(mapOf("type" to "wake_word", "keyword" to keyword))
                    handleWakeWordActivation(record, shortBuf)
                    engine.resetKwsStream()
                    preRollBuffer.clear()
                    continue
                }

                // Case C: NammaHisab open in foreground -> listen directly via Silero VAD
                // Background: fast VAD + Whisper wake-word pronunciation check after allowing KWS 480ms first
                if (vadActive) {
                    silentChunksSinceKwsSpeech = 0
                    consecutiveFgVad++
                    if (isAppInForeground && consecutiveFgVad >= 3 && stateMachine.onDirectSpeechStarted()) {
                        consecutiveFgVad = 0
                        lastWakeKeyword = "Foreground Voice"
                        emitState()
                        handleForegroundDirectUtterance(record, shortBuf)
                        engine.resetKwsStream()
                        preRollBuffer.clear()
                    } else if (!isAppInForeground && consecutiveFgVad >= 5 && stateMachine.onDirectSpeechStarted()) {
                        consecutiveFgVad = 0
                        handleBackgroundSpeechWakeFallback(record, shortBuf)
                        engine.resetKwsStream()
                        preRollBuffer.clear()
                    }
                } else {
                    consecutiveFgVad = 0
                    silentChunksSinceKwsSpeech++
                    if (silentChunksSinceKwsSpeech >= KWS_SILENCE_RESET_CHUNKS) {
                        engine.resetKwsStream()
                        silentChunksSinceKwsSpeech = 0
                    }
                }
            } else if (stateMachine.state == VoiceState.AWAITING_CLARIFICATION) {
                preRollBuffer.write(floatBuf)
                if (clarificationStartMs > 0L && now - clarificationStartMs > currentFollowUpTimeoutMs) {
                    Log.i(TAG, "Session follow-up window expired after ${currentFollowUpTimeoutMs}ms")
                    consecutiveFollowUpVad = 0
                    posEngine.clearPendingState()
                    stateMachine.onCommandTimeout()
                    dismissAssistantSurface()
                    emitState()
                    engine.resetKwsStream()
                    preRollBuffer.clear()
                    continue
                }
                if (vadActive) {
                    consecutiveFollowUpVad++
                    val neededChunks = if (posEngine.hasPendingClarification()) 1 else 2
                    if (consecutiveFollowUpVad >= neededChunks && stateMachine.onClarificationSpeechStarted()) {
                        consecutiveFollowUpVad = 0
                        emitState()
                        handleClarificationFollowUp(record, shortBuf)
                        engine.resetKwsStream()
                        preRollBuffer.clear()
                    }
                } else {
                    consecutiveFollowUpVad = 0
                }
            }
        }
    }

    private fun handleForegroundDirectUtterance(record: AudioRecord, shortBuf: ShortArray) {
        val pipelineStartMs = System.currentTimeMillis()
        val captured = ArrayList<Float>(SAMPLE_RATE * 6)
        for (s in preRollBuffer.snapshot()) {
            captured.add(s)
        }
        activeSurfaceMode = SurfaceMode.IN_APP

        if (!captureUntilSilence(record, shortBuf, captured, requireInitialSpeech = false)) {
            return
        }
        stateMachine.onCommandCaptured()
        emitState()

        val speechOnly = engine.extractSpeechWithSileroVad(captured.toFloatArray())
        if (speechOnly.size < SherpaEngineManager.MIN_ASR_SAMPLES) {
            stateMachine.returnToStandby()
            emitState()
            return
        }
        val verify = engine.verifyOwnerWithScore(speechOnly, SherpaEngineManager.MIN_SPEECH_SAMPLES)
        VoiceEventBus.emit(mapOf("type" to "speaker_accepted", "score" to verify.score.toDouble()))
        transcribeRespondAndReset(record, shortBuf, speechOnly, verify.score, pipelineStartMs)
    }

    private fun handleBackgroundSpeechWakeFallback(record: AudioRecord, shortBuf: ShortArray) {
        val pipelineStartMs = System.currentTimeMillis()
        val captured = ArrayList<Float>(SAMPLE_RATE * 4)
        for (s in preRollBuffer.snapshot()) captured.add(s)

        var kwsMatchedKeyword: String? = null
        if (!captureUntilSilence(
                record = record,
                shortBuf = shortBuf,
                captured = captured,
                requireInitialSpeech = false,
                maxDurationMs = 2400L,
                silenceMs = 380L,
                onKwsHit = { kw ->
                    if (stateMachine.isPermittedWakePhrase(kw)) {
                        kwsMatchedKeyword = kw
                    }
                }
            )
        ) {
            stateMachine.returnToStandby()
            emitState()
            return
        }
        if (kwsMatchedKeyword != null) {
            lastWakeKeyword = kwsMatchedKeyword!!
            Log.i(TAG, "Wake word detected (mid-capture KWS): $lastWakeKeyword")
            VoiceEventBus.emit(mapOf("type" to "wake_word", "keyword" to lastWakeKeyword))
            val wakePrompt = consumeWakeGreetingPrompt()
            openAssistantSurface(
                keyword = lastWakeKeyword,
                status = wakePrompt,
                transcript = localizedSpeakHint(),
                score = 1.0f
            )
            promptAndCaptureCommand(record, shortBuf, pipelineStartMs, initialPrompt = wakePrompt)
            return
        }

        val speechOnly = engine.extractSpeechWithSileroVad(captured.toFloatArray())
        if (speechOnly.size < SherpaEngineManager.WAKE_MIN_SPEECH_SAMPLES) {
            stateMachine.returnToStandby()
            emitState()
            return
        }
        // Pronunciation check first: compute CAM++ softly for telemetry, check Whisper for wake phrase
        val verify = engine.verifyOwnerWithScore(
            speechOnly,
            SherpaEngineManager.WAKE_MIN_SPEECH_SAMPLES,
            SherpaEngineManager.WAKE_SPEAKER_THRESHOLD
        )
        val rawText = engine.transcribeCommand(speechOnly)
        if (!engine.isWakePhraseInTranscript(rawText)) {
            Log.i(TAG, "Background speech ignored (no wake word): '$rawText'")
            stateMachine.returnToStandby()
            emitState()
            return
        }

        Log.i(TAG, "Wake word detected (Whisper pronunciation): '$rawText'")
        lastWakeKeyword = when {
            rawText.contains("hello", ignoreCase = true) -> "Hello Hisab"
            rawText.contains("hey", ignoreCase = true) -> "Hey Hisab"
            else -> "Hisab"
        }
        VoiceEventBus.emit(mapOf("type" to "wake_word", "keyword" to lastWakeKeyword))
        VoiceEventBus.emit(mapOf("type" to "speaker_accepted", "score" to verify.score.toDouble()))

        val cleaned = WakeWordStateMachine.stripActivationPhrase(rawText)
        if (cleaned.isNotBlank()) {
            openAssistantSurface(
                keyword = lastWakeKeyword,
                status = "Listening...",
                transcript = "\"$cleaned\"",
                score = verify.score
            )
            processRecognizedTextAndRespond(record, shortBuf, rawText, cleaned, verify.score, pipelineStartMs)
        } else {
            val wakePrompt = consumeWakeGreetingPrompt()
            openAssistantSurface(
                keyword = lastWakeKeyword,
                status = wakePrompt,
                transcript = localizedSpeakHint(),
                score = verify.score
            )
            promptAndCaptureCommand(record, shortBuf, pipelineStartMs, initialPrompt = wakePrompt)
        }
    }

    private fun handleWakeWordActivation(record: AudioRecord, shortBuf: ShortArray) {
        val pipelineStartMs = System.currentTimeMillis()
        val preRoll = preRollBuffer.snapshot()
        val wakeSpeech = engine.extractSpeechWithSileroVad(preRoll)
        val wakeVerify = engine.verifyOwnerWithScore(
            wakeSpeech,
            SherpaEngineManager.WAKE_MIN_SPEECH_SAMPLES,
            SherpaEngineManager.WAKE_SPEAKER_THRESHOLD
        )
        Log.i(TAG, "Wake KWS '$lastWakeKeyword' score=${wakeVerify.score} samples=${wakeSpeech.size}")
        VoiceEventBus.emit(mapOf("type" to "speaker_accepted", "score" to wakeVerify.score.toDouble()))

        val wakePrompt = consumeWakeGreetingPrompt()
        // Open overlay/lockscreen popup INSTANTLY on pronunciation of Hisab / Hey Hisab / Hello Hisab
        openAssistantSurface(
            keyword = lastWakeKeyword,
            status = wakePrompt,
            transcript = localizedSpeakHint(),
            score = wakeVerify.score
        )

        // Speak once-per-day greeting on 1st call of day, or "Yes?" every subsequent call, and wait for command
        promptAndCaptureCommand(record, shortBuf, pipelineStartMs, initialPrompt = wakePrompt)
    }

    private fun promptAndCaptureCommand(
        record: AudioRecord,
        shortBuf: ShortArray,
        pipelineStartMs: Long,
        initialPrompt: String = localizedAckPrompt()
    ) {
        speakConfirmation(initialPrompt, awaitingClarification = false)
        drainMicUntilTtsDone(record, shortBuf, maxWaitMs = 5500L)
        if (!isRunning.get() || Thread.currentThread().isInterrupted) {
            dismissAssistantSurface()
            return
        }
        stateMachine.beginCommandCaptureAfterPrompt()
        emitState()

        val cmdBuffer = ArrayList<Float>(SAMPLE_RATE * 5)
        val gotSpeech = captureUntilSilence(record, shortBuf, cmdBuffer, requireInitialSpeech = true)
        if (!gotSpeech) {
            dismissAssistantSurface()
            return
        }
        stateMachine.onCommandCaptured()
        emitState()

        val rawCmd = cmdBuffer.toFloatArray()
        var followUpSpeech = engine.extractSpeechWithSileroVad(rawCmd)
        if (followUpSpeech.size < SherpaEngineManager.MIN_ASR_SAMPLES) {
            if (rawCmd.size >= SherpaEngineManager.MIN_ASR_SAMPLES && rms(rawCmd) > SPEECH_RMS_THRESHOLD) {
                followUpSpeech = rawCmd
            } else {
                stateMachine.returnToStandby()
                emitState()
                dismissAssistantSurface()
                return
            }
        }
        val cmdVerify = engine.verifyOwnerWithScore(
            followUpSpeech,
            SherpaEngineManager.WAKE_MIN_SPEECH_SAMPLES,
            SherpaEngineManager.WAKE_SPEAKER_THRESHOLD
        )
        transcribeRespondAndReset(record, shortBuf, followUpSpeech, cmdVerify.score, pipelineStartMs)
    }

    private fun localizedAckPrompt(): String = "Yes?"

    private fun consumeWakeGreetingPrompt(): String {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastDay = prefs.getString(KEY_LAST_DAILY_GREETING_DAY, null)
        if (lastDay != today) {
            prefs.edit().putString(KEY_LAST_DAILY_GREETING_DAY, today).apply()
            return when (selectedLanguage) {
                "ta" -> "Vanakkam! Naan NammaHisab, unga kadai billing and stock help panna ready."
                "hi" -> "नमस्ते! मैं नम्माहिसाब हूँ। आपकी दुकान की बिक्री और स्टॉक में मदद के लिए तैयार हूँ।"
                "kn" -> "ನಮಸ್ಕಾರ! ನಾನು ನಮ್ಮಹಿಸಾಬ್. ನಿಮ್ಮ ಅಂಗಡಿಯ ಮಾರಾಟ ಮತ್ತು ಸ್ಟಾಕ್ ಸಹಾಯಕ್ಕೆ ಸಿದ್ಧವಾಗಿದ್ದೇನೆ."
                else -> "Hello! I am NammaHisab, ready to help with your shop sales and stock."
            }
        }
        return localizedAckPrompt()
    }

    private fun localizedSpeakHint(): String = when (selectedLanguage) {
        "ta" -> "Pesunga..."
        "hi" -> "बोलिए..."
        "kn" -> "ಮಾತನಾಡಿ..."
        else -> "Speak your command..."
    }

    private fun handleClarificationFollowUp(record: AudioRecord, shortBuf: ShortArray) {
        val pipelineStartMs = System.currentTimeMillis()
        val captured = ArrayList<Float>(SAMPLE_RATE * 5)
        for (s in preRollBuffer.snapshot()) captured.add(s)

        val pendingQuestion = posEngine.hasPendingClarification()
        overlayManager.cancelAutoDismiss()
        updateAssistantSurface(status = "Listening...", transcript = localizedSpeakHint())
        val gotAudio = captureUntilSilence(
            record = record,
            shortBuf = shortBuf,
            captured = captured,
            requireInitialSpeech = false,
            maxDurationMs = if (pendingQuestion) 5000L else MAX_COMMAND_MS,
            silenceMs = if (pendingQuestion) 500L else ENDPOINT_SILENCE_MS
        )
        if (!gotAudio) {
            posEngine.clearPendingState()
            dismissAssistantSurface()
            return
        }
        stateMachine.onCommandCaptured()
        emitState()

        val rawArr = captured.toFloatArray()
        var speechOnly = engine.extractSpeechWithSileroVad(rawArr)
        // Never lose a crisp 1-word "Cash" / "UPI" answer if Silero VAD trimmed it too short
        if (speechOnly.size < SherpaEngineManager.MIN_ASR_SAMPLES) {
            if (pendingQuestion && rawArr.size >= SherpaEngineManager.MIN_ASR_SAMPLES && rms(rawArr) > SPEECH_RMS_THRESHOLD) {
                speechOnly = rawArr
            } else {
                stateMachine.onClarificationPrompted()
                emitState()
                return
            }
        }
        val verify = engine.verifyOwnerWithScore(
            speechOnly,
            SherpaEngineManager.WAKE_MIN_SPEECH_SAMPLES,
            SherpaEngineManager.WAKE_SPEAKER_THRESHOLD
        )
        transcribeRespondAndReset(record, shortBuf, speechOnly, verify.score, pipelineStartMs)
    }

    private fun captureUntilSilence(
        record: AudioRecord,
        shortBuf: ShortArray,
        captured: ArrayList<Float>,
        requireInitialSpeech: Boolean,
        maxDurationMs: Long = MAX_COMMAND_MS,
        silenceMs: Long = ENDPOINT_SILENCE_MS,
        onKwsHit: ((String) -> Unit)? = null
    ): Boolean {
        engine.resetVad()
        val startMs = System.currentTimeMillis()
        var speechDetected = !requireInitialSpeech
        var lastSpeechMs = startMs

        while (isRunning.get() && !Thread.currentThread().isInterrupted) {
            val now = System.currentTimeMillis()
            if (!speechDetected && now - startMs > stateMachine.commandTimeoutMs) {
                stateMachine.onCommandTimeout()
                emitState()
                VoiceEventBus.emit(mapOf("type" to "timeout"))
                return false
            }
            if (speechDetected && now - lastSpeechMs > silenceMs) {
                break
            }
            if (now - startMs > maxDurationMs) {
                break
            }

            val read = record.read(shortBuf, 0, shortBuf.size)
            if (read < 0) {
                VoiceEventBus.emit(mapOf("type" to "mic_error", "message" to "Microphone read error: $read"))
                stopShift()
                return false
            }
            if (read == 0) continue

            val chunk = normalizeMicChunk(shortBuf, read)
            for (s in chunk) captured.add(s)
            if (onKwsHit != null) {
                val kw = engine.feedKws(chunk)?.removePrefix("@")?.replace('_', ' ')?.trim()
                if (kw != null) {
                    onKwsHit(kw)
                    return true
                }
            }

            val level = rms(chunk)
            val vadActive = level > SPEECH_RMS_THRESHOLD && engine.isLiveSpeechDetected(chunk)
            val uiLevel = (level * 12f).coerceIn(0f, 1f)
            overlayManager.updateWaveLevel(uiLevel)
            VoiceEventBus.emit(
                mapOf(
                    "type" to "mic_telemetry",
                    "level" to uiLevel,
                    "rms" to level.toDouble(),
                    "vadActive" to vadActive,
                    "foregroundMode" to isAppInForeground
                )
            )
            if (vadActive) {
                speechDetected = true
                lastSpeechMs = now
            }
        }
        return true
    }

    private fun transcribeRespondAndReset(
        record: AudioRecord,
        shortBuf: ShortArray,
        speechOnly: FloatArray,
        similarityScore: Float,
        pipelineStartMs: Long
    ) {
        stateMachine.onSpeakerVerified()
        emitState()
        updateAssistantSurface(
            status = "Understanding...",
            transcript = localizedSpeakHint(),
            score = similarityScore
        )

        val rawText = engine.transcribeCommand(speechOnly)
        val cleanedText = WakeWordStateMachine.stripActivationPhrase(rawText)
        Log.i(TAG, "Whisper Base raw='$rawText' cleaned='$cleanedText'")
        processRecognizedTextAndRespond(record, shortBuf, rawText, cleanedText, similarityScore, pipelineStartMs)
    }

    private fun processRecognizedTextAndRespond(
        record: AudioRecord,
        shortBuf: ShortArray,
        rawText: String,
        cleanedText: String,
        similarityScore: Float,
        pipelineStartMs: Long
    ) {
        val totalLatencyMs = System.currentTimeMillis() - pipelineStartMs
        stateMachine.onTranscriptionComplete()
        emitState()

        if (cleanedText.isBlank()) {
            val surfaceOpen = activeSurfaceMode == SurfaceMode.WINDOW_OVERLAY ||
                activeSurfaceMode == SurfaceMode.LOCKSCREEN_ACTIVITY
            if (!surfaceOpen && !posEngine.hasPendingClarification() && engine.isWakePhraseInTranscript(rawText)) {
                promptAndCaptureCommand(record, shortBuf, pipelineStartMs, initialPrompt = consumeWakeGreetingPrompt())
                return
            }
            if (surfaceOpen || posEngine.hasPendingClarification()) {
                if (!posEngine.hasPendingClarification()) {
                    updateAssistantSurface(status = "Listening...", transcript = localizedSpeakHint())
                }
                currentFollowUpTimeoutMs = if (posEngine.hasPendingClarification()) QUESTION_TIMEOUT_MS else SESSION_FOLLOWUP_TIMEOUT_MS
                clarificationStartMs = System.currentTimeMillis()
                stateMachine.onClarificationPrompted()
                emitState()
            } else {
                stateMachine.returnToStandby()
                emitState()
            }
            return
        }

        val posResult: PosTurnResult = posEngine.processUtterance(cleanedText)
        if (posResult.dbUpdated) {
            VoiceEventBus.emit(mapOf("type" to "pos_updated", "snapshot" to posRepo.getSnapshot().toMap()))
        }

        VoiceEventBus.emit(
            mapOf(
                "type" to "command",
                "rawText" to rawText,
                "text" to cleanedText,
                "cardTitle" to posResult.cardTitle,
                "cardSubtitle" to posResult.cardSubtitle,
                "spokenReply" to posResult.spokenReply,
                "requiresPin" to posResult.requiresPin,
                "score" to similarityScore.toDouble(),
                "latencyMs" to totalLatencyMs
            )
        )

        updateAssistantSurface(
            status = posResult.cardTitle,
            transcript = posResult.cardSubtitle.ifBlank { "\"$cleanedText\"" },
            response = posResult.spokenReply,
            score = similarityScore,
            requiresPin = posResult.requiresPin
        )

        val surfaceOpen = activeSurfaceMode == SurfaceMode.WINDOW_OVERLAY ||
            activeSurfaceMode == SurfaceMode.LOCKSCREEN_ACTIVITY
        // Keep popup open for 5s follow-up window after execution (or 8.5s when awaiting a question reply)
        val keepWindowOpen = !posResult.requiresPin && (posResult.awaitingClarification || surfaceOpen)
        currentFollowUpTimeoutMs = if (posResult.awaitingClarification) QUESTION_TIMEOUT_MS else SESSION_FOLLOWUP_TIMEOUT_MS

        if (posResult.spokenReply.isNotBlank()) {
            speakConfirmation(posResult.spokenReply, awaitingClarification = keepWindowOpen)
            drainMicUntilTtsDone(record, shortBuf, maxWaitMs = 7000L)
            if (keepWindowOpen) {
                clarificationStartMs = System.currentTimeMillis()
                stateMachine.onClarificationPrompted()
                emitState()
            }
        } else if (keepWindowOpen) {
            clarificationStartMs = System.currentTimeMillis()
            stateMachine.onClarificationPrompted()
            emitState()
        } else {
            stateMachine.returnToStandby()
            emitState()
        }
    }

    private fun drainMicUntilTtsDone(record: AudioRecord, shortBuf: ShortArray, maxWaitMs: Long) {
        val waitStart = System.currentTimeMillis()
        while (isRunning.get() && !Thread.currentThread().isInterrupted) {
            record.read(shortBuf, 0, shortBuf.size)
            val elapsed = System.currentTimeMillis() - waitStart
            if ((!ttsSpeakingLockout && !stateMachine.isTtsPlaying && elapsed > 200L) || elapsed >= maxWaitMs) {
                break
            }
        }
        val tailStart = System.currentTimeMillis()
        while (isRunning.get() && !Thread.currentThread().isInterrupted &&
            System.currentTimeMillis() - tailStart < POST_TTS_ECHO_TAIL_MS
        ) {
            record.read(shortBuf, 0, shortBuf.size)
        }
        ttsSpeakingLockout = false
        preRollBuffer.clear()
        engine.resetKwsStream()
    }

    private fun openAssistantSurface(
        keyword: String,
        status: String,
        transcript: String,
        score: Float
    ) {
        if (isAppInForeground) {
            activeSurfaceMode = SurfaceMode.IN_APP
            return
        }

        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val lockedOrScreenOff = km.isKeyguardLocked || !pm.isInteractive

        if (lockedOrScreenOff) {
            activeSurfaceMode = SurfaceMode.LOCKSCREEN_ACTIVITY
            overlayManager.wakeScreenBriefly()
            try {
                val intent = Intent(this, LockscreenAssistantActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                    putExtra(LockscreenAssistantActivity.EXTRA_KEYWORD, keyword)
                    putExtra(LockscreenAssistantActivity.EXTRA_STATUS, status)
                    putExtra(LockscreenAssistantActivity.EXTRA_TRANSCRIPT, transcript)
                    putExtra(LockscreenAssistantActivity.EXTRA_SCORE, score)
                }
                val fullScreenPi = PendingIntent.getActivity(
                    this,
                    LOCKSCREEN_NOTIFICATION_ID,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val lockNotif = NotificationCompat.Builder(this, LOCKSCREEN_CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle(keyword)
                    .setContentText(status)
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setCategory(NotificationCompat.CATEGORY_CALL)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setAutoCancel(true)
                    .setTimeoutAfter(15000L)
                    .setFullScreenIntent(fullScreenPi, true)
                    .build()
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(LOCKSCREEN_NOTIFICATION_ID, lockNotif)
                startActivity(intent)
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to launch LockscreenAssistantActivity", t)
            }
            return
        }

        val shown = overlayManager.show(
            keyword = keyword,
            statusText = status,
            transcriptText = transcript,
            similarityScore = score,
            onPinSubmit = { pin -> Thread { handlePinVerification(pin) }.start() },
            onDismissedByUser = {
                posEngine.clearPendingState()
                activeSurfaceMode = SurfaceMode.NONE
            }
        )
        activeSurfaceMode = if (shown) SurfaceMode.WINDOW_OVERLAY else SurfaceMode.NONE
    }

    private fun updateAssistantSurface(
        status: String? = null,
        transcript: String? = null,
        response: String? = null,
        score: Float? = null,
        requiresPin: Boolean? = null
    ) {
        when (activeSurfaceMode) {
            SurfaceMode.WINDOW_OVERLAY -> {
                overlayManager.cancelAutoDismiss()
                overlayManager.update(status, transcript, response, score, requiresPin)
            }
            SurfaceMode.LOCKSCREEN_ACTIVITY -> {
                VoiceEventBus.emit(
                    mapOf(
                        "type" to "overlay_update",
                        "status" to status,
                        "transcript" to transcript,
                        "response" to response,
                        "score" to score?.toDouble(),
                        "requiresPin" to requiresPin
                    )
                )
            }
            SurfaceMode.IN_APP, SurfaceMode.NONE -> Unit
        }
    }

    private fun scheduleSurfaceAutoDismiss(delayMs: Long) {
        when (activeSurfaceMode) {
            SurfaceMode.WINDOW_OVERLAY -> overlayManager.scheduleAutoDismiss(delayMs)
            SurfaceMode.LOCKSCREEN_ACTIVITY -> VoiceEventBus.emit(
                mapOf("type" to "overlay_schedule_dismiss", "delayMs" to delayMs)
            )
            SurfaceMode.IN_APP, SurfaceMode.NONE -> Unit
        }
        activeSurfaceMode = SurfaceMode.NONE
    }

    private fun dismissAssistantSurface() {
        overlayManager.dismiss()
        VoiceEventBus.emit(mapOf("type" to "overlay_dismiss"))
        try {
            getSystemService(NotificationManager::class.java).cancel(LOCKSCREEN_NOTIFICATION_ID)
        } catch (_: Exception) {
        }
        activeSurfaceMode = SurfaceMode.NONE
    }

    private fun rms(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sum = 0.0
        for (s in samples) sum += s * s
        return sqrt(sum / samples.size).toFloat()
    }

    private fun emitState() {
        VoiceEventBus.emit(mapOf("type" to "state", "state" to stateMachine.state.name))
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NammaHisab::WakeWordLock").apply {
            acquire()
        }
    }

    private fun releaseWakeLock() {
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
        wakeLock = null
    }

    private fun releaseAudioRecord() {
        try {
            echoCanceler?.release()
        } catch (_: Exception) {
        }
        echoCanceler = null
        try {
            automaticGainControl?.release()
        } catch (_: Exception) {
        }
        automaticGainControl = null
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "NammaHisab Voice Shift",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)

            val lockChannel = NotificationChannel(
                LOCKSCREEN_CHANNEL_ID,
                "NammaHisab Wake Popup",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(lockChannel)
        }
    }

    private fun buildNotification(content: String): Notification {
        val stopIntent = Intent(this, WakeWordForegroundService::class.java).apply {
            action = ACTION_STOP_SHIFT
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("NammaHisab Shift Active")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop Shift", stopPendingIntent)
            .build()
    }

    override fun onDestroy() {
        isRunning.set(false)
        isServiceRunning.set(false)
        releaseAudioRecord()
        releaseWakeLock()
        dismissAssistantSurface()
        tts?.shutdown()
        engine.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
