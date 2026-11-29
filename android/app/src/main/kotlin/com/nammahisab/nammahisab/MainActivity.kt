package com.nammahisab.nammahisab

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.nammahisab.nammahisab.pos.RoomPosRepository
import com.nammahisab.nammahisab.voice.ModelManager
import com.nammahisab.nammahisab.voice.OwnerVoiceStore
import com.nammahisab.nammahisab.voice.SherpaEngineManager
import com.nammahisab.nammahisab.voice.VoiceEventBus
import com.nammahisab.nammahisab.voice.WakeWordForegroundService
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import java.io.File
import kotlin.math.sqrt

class MainActivity : FlutterActivity() {
    private val methodChannelName = "com.nammahisab/voice"
    private val eventChannelName = "com.nammahisab/voice_events"
    private val micPermissionCode = 2001

    private val enrollmentEmbeddings = mutableListOf<FloatArray>()
    private var enrollmentEngine: SherpaEngineManager? = null
    private var eventSink: EventChannel.EventSink? = null
    private var pendingPermissionResult: MethodChannel.Result? = null

    private val busListener: (Map<String, Any?>) -> Unit = { event ->
        runOnUiThread {
            eventSink?.success(event)
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        EventChannel(flutterEngine.dartExecutor.binaryMessenger, eventChannelName)
            .setStreamHandler(object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    eventSink = events
                    VoiceEventBus.register(busListener)
                }

                override fun onCancel(arguments: Any?) {
                    VoiceEventBus.unregister(busListener)
                    eventSink = null
                }
            })

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, methodChannelName)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "hasPermissions" -> {
                        result.success(hasMicPermission())
                    }
                    "requestPermissions" -> {
                        if (hasMicPermission() && hasNotificationPermission()) {
                            result.success(true)
                        } else {
                            pendingPermissionResult?.success(hasMicPermission())
                            pendingPermissionResult = result
                            requestMicAndNotificationPermissions()
                        }
                    }
                    "hasBackgroundPermissions" -> {
                        result.success(
                            mapOf(
                                "overlayGranted" to canDrawOverlays(),
                                "batteryIgnored" to isIgnoringBatteryOptimizations(),
                                "notificationsGranted" to hasNotificationPermission()
                            )
                        )
                    }
                    "requestOverlayPermission" -> {
                        requestOverlayPermission()
                        result.success(canDrawOverlays())
                    }
                    "requestBatteryExemption" -> {
                        requestBatteryOptimizationExemptionIfNeeded()
                        result.success(isIgnoringBatteryOptimizations())
                    }
                    "isShiftRunning" -> {
                        result.success(WakeWordForegroundService.isServiceRunning.get())
                    }
                    "getPosSnapshot" -> {
                        Thread {
                            val snap = RoomPosRepository(applicationContext).getSnapshot().toMap()
                            runOnUiThread { result.success(snap) }
                        }.start()
                    }
                    "verifyOwnerPin" -> {
                        val pin = call.argument<String>("pin") ?: ""
                        if (WakeWordForegroundService.isServiceRunning.get()) {
                            val intent = Intent(this, WakeWordForegroundService::class.java).apply {
                                action = WakeWordForegroundService.ACTION_VERIFY_PIN
                                putExtra(WakeWordForegroundService.EXTRA_PIN, pin)
                            }
                            startService(intent)
                        }
                        result.success(true)
                    }
                    "cancelPinAction" -> {
                        if (WakeWordForegroundService.isServiceRunning.get()) {
                            val intent = Intent(this, WakeWordForegroundService::class.java).apply {
                                action = WakeWordForegroundService.ACTION_CANCEL_PIN
                            }
                            startService(intent)
                        }
                        result.success(true)
                    }
                    "setAppForeground" -> {
                        val inForeground = call.argument<Boolean>("inForeground") ?: true
                        if (WakeWordForegroundService.isServiceRunning.get()) {
                            val intent = Intent(this, WakeWordForegroundService::class.java).apply {
                                action = WakeWordForegroundService.ACTION_SET_FOREGROUND_MODE
                                putExtra(WakeWordForegroundService.EXTRA_FOREGROUND, inForeground)
                            }
                            startService(intent)
                        }
                        result.success(true)
                    }
                    "getModelStatus" -> {
                        val mm = ModelManager(applicationContext)
                        result.success(
                            mapOf(
                                "ready" to mm.areAllModelsReady(),
                                "downloadedBytes" to mm.downloadedBytes(),
                                "totalBytes" to mm.totalBytes(),
                                "importPath" to mm.defaultImportDir.absolutePath
                            )
                        )
                    }
                    "downloadModels" -> {
                        Thread {
                            val mm = ModelManager(applicationContext)
                            val ok = try {
                                mm.downloadMissingModels { fileName, progress ->
                                    VoiceEventBus.emit(
                                        mapOf(
                                            "type" to "model_progress",
                                            "file" to fileName,
                                            "progress" to progress
                                        )
                                    )
                                }
                            } catch (t: Throwable) {
                                Log.e("MainActivity", "downloadModels failed", t)
                                false
                            }
                            runOnUiThread {
                                result.success(
                                    mapOf(
                                        "ok" to ok,
                                        "error" to mm.lastError
                                    )
                                )
                            }
                        }.start()
                    }
                    "importLocalModels" -> {
                        val customPath = call.argument<String>("path")
                        Thread {
                            val mm = ModelManager(applicationContext)
                            val ok = try {
                                val dir = if (!customPath.isNullOrBlank()) File(customPath) else mm.defaultImportDir
                                mm.importFromDirectory(dir) { fileName, progress ->
                                    VoiceEventBus.emit(
                                        mapOf(
                                            "type" to "model_progress",
                                            "file" to fileName,
                                            "progress" to progress
                                        )
                                    )
                                }
                            } catch (t: Throwable) {
                                Log.e("MainActivity", "importLocalModels failed", t)
                                false
                            }
                            runOnUiThread {
                                result.success(
                                    mapOf(
                                        "ok" to ok,
                                        "error" to mm.lastError
                                    )
                                )
                            }
                        }.start()
                    }
                    "hasOwnerProfile" -> {
                        result.success(OwnerVoiceStore(applicationContext).hasProfile())
                    }
                    "resetOwnerProfile" -> {
                        enrollmentEmbeddings.clear()
                        releaseEnrollmentEngine()
                        val ok = OwnerVoiceStore(applicationContext).deleteProfile()
                        result.success(ok)
                    }
                    "recordEnrollmentSample" -> {
                        val sampleIndex = call.argument<Int>("index") ?: 0
                        val lang = call.argument<String>("language") ?: loadSelectedLanguage()
                        saveSelectedLanguage(lang)
                        Thread {
                            val res = try {
                                recordSingleEnrollmentSample(sampleIndex, lang)
                            } catch (t: Throwable) {
                                Log.e("MainActivity", "recordEnrollmentSample failed", t)
                                mapOf(
                                    "ok" to false,
                                    "transcript" to "",
                                    "error" to (t.message ?: "Recording failed")
                                )
                            }
                            runOnUiThread { result.success(res) }
                        }.start()
                    }
                    "getAsrLanguage" -> {
                        result.success(loadSelectedLanguage())
                    }
                    "saveAsrLanguage" -> {
                        val lang = call.argument<String>("language") ?: "en"
                        saveSelectedLanguage(lang)
                        if (WakeWordForegroundService.isServiceRunning.get()) {
                            val intent = Intent(this, WakeWordForegroundService::class.java).apply {
                                action = WakeWordForegroundService.ACTION_SET_LANGUAGE
                                putExtra(WakeWordForegroundService.EXTRA_LANGUAGE, lang)
                            }
                            startService(intent)
                        }
                        result.success(true)
                    }
                    "finalizeEnrollment" -> {
                        Thread {
                            val ok = try {
                                val mgr = getOrCreateEnrollmentEngine()
                                if (mgr.initEnrollmentEngines()) {
                                    mgr.enrollOwnerFromThreeEmbeddings(enrollmentEmbeddings.toList())
                                } else {
                                    false
                                }
                            } catch (t: Throwable) {
                                Log.e("MainActivity", "finalizeEnrollment failed", t)
                                false
                            } finally {
                                releaseEnrollmentEngine()
                            }
                            if (ok) enrollmentEmbeddings.clear()
                            runOnUiThread { result.success(ok) }
                        }.start()
                    }
                    "startShift" -> {
                        if (!hasMicPermission()) {
                            result.error("PERMISSION_DENIED", "Microphone permission required", null)
                            return@setMethodCallHandler
                        }
                        if (!OwnerVoiceStore(applicationContext).hasProfile()) {
                            result.error("NO_PROFILE", "Complete owner voice registration first", null)
                            return@setMethodCallHandler
                        }
                        val lang = call.argument<String>("language") ?: loadSelectedLanguage()
                        saveSelectedLanguage(lang)
                        releaseEnrollmentEngine()
                        val intent = Intent(this, WakeWordForegroundService::class.java).apply {
                            action = WakeWordForegroundService.ACTION_START_SHIFT
                            putExtra(WakeWordForegroundService.EXTRA_LANGUAGE, lang)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            startForegroundService(intent)
                        } else {
                            startService(intent)
                        }
                        result.success(true)
                    }
                    "setAsrLanguage" -> {
                        val lang = call.argument<String>("language") ?: "en"
                        if (WakeWordForegroundService.isServiceRunning.get()) {
                            val intent = Intent(this, WakeWordForegroundService::class.java).apply {
                                action = WakeWordForegroundService.ACTION_SET_LANGUAGE
                                putExtra(WakeWordForegroundService.EXTRA_LANGUAGE, lang)
                            }
                            startService(intent)
                        }
                        result.success(true)
                    }
                    "stopShift" -> {
                        val intent = Intent(this, WakeWordForegroundService::class.java).apply {
                            action = WakeWordForegroundService.ACTION_STOP_SHIFT
                        }
                        startService(intent)
                        result.success(true)
                    }
                    "speakConfirmation" -> {
                        val text = call.argument<String>("text") ?: ""
                        val awaiting = call.argument<Boolean>("awaitingClarification") ?: false
                        val intent = Intent(this, WakeWordForegroundService::class.java).apply {
                            action = WakeWordForegroundService.ACTION_SPEAK_CONFIRMATION
                            putExtra(WakeWordForegroundService.EXTRA_TEXT, text)
                            putExtra(WakeWordForegroundService.EXTRA_AWAITING_CLARIFICATION, awaiting)
                        }
                        startService(intent)
                        result.success(true)
                    }
                    "addInventoryItem" -> {
                        val name = call.argument<String>("name") ?: ""
                        val costPrice = call.argument<Int>("costPrice") ?: 0
                        val sellPrice = call.argument<Int>("sellPrice") ?: 0
                        val stockQty = call.argument<Int>("stockQty") ?: 0
                        val minStock = call.argument<Int>("minStock") ?: 5
                        val aliases = call.argument<String>("aliases") ?: ""
                        Thread {
                            try {
                                val repo = RoomPosRepository(applicationContext)
                                repo.addInventoryItem(name, costPrice, sellPrice, stockQty, minStock, aliases)
                                runOnUiThread { result.success(true) }
                            } catch (t: Throwable) {
                                runOnUiThread { result.success(false) }
                            }
                        }.start()
                    }
                    "updateInventoryItem" -> {
                        val id = call.argument<Int>("id") ?: 0
                        val name = call.argument<String>("name") ?: ""
                        val costPrice = call.argument<Int>("costPrice") ?: 0
                        val sellPrice = call.argument<Int>("sellPrice") ?: 0
                        val stockQty = call.argument<Int>("stockQty") ?: 0
                        val minStock = call.argument<Int>("minStock") ?: 5
                        Thread {
                            try {
                                val repo = RoomPosRepository(applicationContext)
                                repo.updateInventoryItem(id, name, costPrice, sellPrice, stockQty, minStock)
                                runOnUiThread { result.success(true) }
                            } catch (t: Throwable) {
                                runOnUiThread { result.success(false) }
                            }
                        }.start()
                    }
                    "deleteInventoryItem" -> {
                        val id = call.argument<Int>("id") ?: 0
                        Thread {
                            try {
                                val repo = RoomPosRepository(applicationContext)
                                val ok = repo.deleteInventoryItem(id)
                                runOnUiThread { result.success(ok) }
                            } catch (t: Throwable) {
                                runOnUiThread { result.success(false) }
                            }
                        }.start()
                    }
                    else -> result.notImplemented()
                }
            }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == micPermissionCode) {
            val cb = pendingPermissionResult
            pendingPermissionResult = null
            cb?.success(hasMicPermission())
        }
    }

    @Synchronized
    private fun getOrCreateEnrollmentEngine(): SherpaEngineManager {
        return enrollmentEngine ?: SherpaEngineManager(applicationContext).also {
            enrollmentEngine = it
        }
    }

    @Synchronized
    private fun releaseEnrollmentEngine() {
        try {
            enrollmentEngine?.release()
        } catch (_: Throwable) {
        }
        enrollmentEngine = null
    }

    private fun loadSelectedLanguage(): String {
        val prefs = getSharedPreferences("nammahisab_prefs", Context.MODE_PRIVATE)
        return prefs.getString("asr_language", "en") ?: "en"
    }

    private fun saveSelectedLanguage(lang: String) {
        getSharedPreferences("nammahisab_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("asr_language", lang)
            .apply()
    }

    /**
     * Captures live speech using Silero VAD endpointing, verifies the spoken words
     * match the localized prompt phrase in [language] using Whisper Base INT8,
     * and extracts the CAM++ speaker embedding.
     */
    private fun recordSingleEnrollmentSample(sampleIndex: Int, language: String): Map<String, Any?> {
        if (!hasMicPermission()) {
            return mapOf("ok" to false, "transcript" to "", "error" to "Microphone permission required")
        }

        val mgr = getOrCreateEnrollmentEngine()
        mgr.setAsrLanguage(language)
        if (!mgr.initEnrollmentEngines()) {
            return mapOf("ok" to false, "transcript" to "", "error" to (mgr.lastError ?: "Engine init failed"))
        }
        mgr.resetVad()

        val sampleRate = 16000
        val minCaptureSamples = if (sampleIndex == 0) sampleRate else (sampleRate * 1.6).toInt()
        // 96ms = 3 x 512 samples for exact Silero VAD alignment
        val chunkSamples = 1536
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            return mapOf("ok" to false, "transcript" to "", "error" to "AudioRecord unavailable")
        }

        var record: AudioRecord? = null
        val preVoiceChunks = ArrayDeque<FloatArray>(5)
        val captured = ArrayList<Float>(sampleRate * 8)

        try {
            record = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, chunkSamples * 2 * 4)
            )
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                return mapOf("ok" to false, "transcript" to "", "error" to "Microphone init failed")
            }

            record.startRecording()
            val shortBuf = ShortArray(chunkSamples)
            val startMs = System.currentTimeMillis()
            var speechStarted = false
            var lastSpeechMs = startMs

            while (true) {
                val now = System.currentTimeMillis()
                if (!speechStarted && now - startMs > 7000L) {
                    return mapOf(
                        "ok" to false,
                        "transcript" to "",
                        "error" to "No clear speech detected. Repeat the phrase clearly."
                    )
                }
                if (speechStarted && now - lastSpeechMs > 1100L && captured.size >= minCaptureSamples) {
                    break
                }
                if (now - startMs > 9000L) {
                    break
                }

                val read = record.read(shortBuf, 0, shortBuf.size)
                if (read < 0) {
                    return mapOf("ok" to false, "transcript" to "", "error" to "Microphone read error")
                }
                if (read == 0) continue

                var sum = 0.0
                val chunk = FloatArray(read)
                for (i in 0 until read) {
                    val f = shortBuf[i] / 32768.0f
                    chunk[i] = f
                    sum += f * f
                }
                val level = sqrt(sum / read).toFloat()
                val isVadSpeech = level > 0.008f && mgr.isLiveSpeechDetected(chunk)
                VoiceEventBus.emit(
                    mapOf(
                        "type" to "voice_level",
                        "level" to (level * 12f).coerceIn(0f, 1f),
                        "rms" to level.toDouble(),
                        "vadActive" to isVadSpeech
                    )
                )

                if (!speechStarted) {
                    if (preVoiceChunks.size >= 4) preVoiceChunks.removeFirst()
                    preVoiceChunks.addLast(chunk)
                    if (isVadSpeech) {
                        speechStarted = true
                        lastSpeechMs = now
                        for (pre in preVoiceChunks) {
                            for (s in pre) captured.add(s)
                        }
                        preVoiceChunks.clear()
                    }
                } else {
                    for (s in chunk) captured.add(s)
                    if (isVadSpeech) {
                        lastSpeechMs = now
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e("MainActivity", "AudioRecord error", t)
            return mapOf("ok" to false, "transcript" to "", "error" to (t.message ?: "Mic read failed"))
        } finally {
            VoiceEventBus.emit(mapOf("type" to "voice_level", "level" to 0f, "rms" to 0.0, "vadActive" to false))
            try { record?.stop() } catch (_: Throwable) {}
            try { record?.release() } catch (_: Throwable) {}
        }

        val floatSamples = captured.toFloatArray()
        return try {
            val minSpeechSamples = if (sampleIndex == 0) {
                SherpaEngineManager.WAKE_MIN_SPEECH_SAMPLES
            } else {
                SherpaEngineManager.MIN_SPEECH_SAMPLES
            }
            val speechOnly = mgr.extractSpeechWithSileroVad(floatSamples)
            if (speechOnly.size < minSpeechSamples) {
                return mapOf(
                    "ok" to false,
                    "transcript" to "",
                    "error" to "Could not hear clearly. Please repeat the phrase."
                )
            }

            val transcript = mgr.transcribeCommand(speechOnly)
            if (!mgr.matchesEnrollmentPhrase(sampleIndex, transcript)) {
                return mapOf(
                    "ok" to false,
                    "transcript" to transcript,
                    "error" to "Not matched. Please repeat clearly."
                )
            }

            val embedding = mgr.computeSpeakerEmbeddingFromSpeech(speechOnly, minSpeechSamples)
            if (embedding == null) {
                return mapOf(
                    "ok" to false,
                    "transcript" to transcript,
                    "error" to (mgr.lastError ?: "Could not extract voice profile. Retry.")
                )
            }

            while (enrollmentEmbeddings.size <= sampleIndex) {
                enrollmentEmbeddings.add(FloatArray(0))
            }
            enrollmentEmbeddings[sampleIndex] = embedding
            mapOf("ok" to true, "transcript" to transcript, "error" to null)
        } finally {
            floatSamples.fill(0f)
        }
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasNotificationPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
    }

    private fun canDrawOverlays(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun requestMicAndNotificationPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), micPermissionCode)
    }

    private fun requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (_: Throwable) {
            }
        }
    }

    private fun requestBatteryOptimizationExemptionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (_: Throwable) {
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        WakeWordForegroundService.appInForeground = true
    }

    override fun onPause() {
        WakeWordForegroundService.appInForeground = false
        super.onPause()
    }

    override fun onStop() {
        WakeWordForegroundService.appInForeground = false
        super.onStop()
    }

    override fun onDestroy() {
        releaseEnrollmentEngine()
        super.onDestroy()
    }
}
