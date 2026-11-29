package com.nammahisab.nammahisab.voice

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingManager
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlin.math.abs
import kotlin.math.sqrt

data class SpeakerVerifyResult(
    val verified: Boolean,
    val score: Float
)

/**
 * Manages official Sherpa-ONNX engines loaded from external model storage:
 * 1. KeywordSpotter (Zipformer Gigaspeech INT8)
 * 2. Silero VAD (silero_vad.onnx)
 * 3. SpeakerEmbeddingExtractor + SpeakerEmbeddingManager (CAM++)
 * 4. OfflineRecognizer (Whisper Base Multilingual INT8) loaded & invoked on-demand
 */
class SherpaEngineManager(private val context: Context) {
    private val modelManager = ModelManager(context)
    private val ownerStore = OwnerVoiceStore(context)

    private var keywordSpotter: KeywordSpotter? = null
    private var kwsStream: OnlineStream? = null
    private var vad: Vad? = null
    private var speakerExtractor: SpeakerEmbeddingExtractor? = null
    private var speakerManager: SpeakerEmbeddingManager? = null
    private var whisperRecognizer: OfflineRecognizer? = null

    var lastError: String? = null
        private set

    private var asrLanguage: String = "en"

    companion object {
        private const val TAG = "SherpaEngineManager"
        const val SAMPLE_RATE = 16000
        const val WAKE_MIN_SPEECH_SAMPLES = 1200  // 0.075s usable speech @ 16kHz
        const val MIN_ASR_SAMPLES = 1200          // 0.075s minimum speech for Whisper (catches crisp Cash/UPI)
        const val MIN_SPEECH_SAMPLES = 3200       // 0.20s usable speech for diagnostic CAM++
        const val WAKE_SPEAKER_THRESHOLD = 0.05f
        const val SPEAKER_THRESHOLD = 0.10f
        const val ENROLL_CONSISTENCY_THRESHOLD = 0.35f
        const val OWNER_NAME = "owner"

        private val HALLUCINATIONS = setOf(
            "thank you",
            "thank you.",
            "thank you!",
            "thanks",
            "thanks.",
            "thanks for watching",
            "thanks for watching.",
            "thank you for watching",
            "thank you for watching.",
            "thank you so much for watching",
            "thank you so much for watching.",
            "thank you very much",
            "thank you very much.",
            "this is a very good thing to do",
            "this is a very good thing to do.",
            "yes",
            "yes.",
            "yes?",
            "yeah",
            "yeah.",
            "okay",
            "okay.",
            "ok",
            "ok.",
            "oh",
            "oh.",
            "hmm",
            "hmm.",
            "uh",
            "um",
            "so",
            "so.",
            "well",
            "well.",
            "the",
            "the.",
            "but",
            "but.",
            "see",
            "see.",
            "you",
            "you.",
            "bye",
            "bye.",
            "bye-bye",
            "bye-bye.",
            "subscribe",
            "amara.org"
        )
    }

    fun initEnrollmentEngines(): Boolean {
        if (!modelManager.areAllModelsReady()) {
            lastError = "Models not ready"
            return false
        }
        return try {
            initVad()
            initSpeakerVerification()
            vad != null && speakerExtractor != null
        } catch (t: Throwable) {
            Log.e(TAG, "initEnrollmentEngines failed", t)
            lastError = t.message ?: t.javaClass.simpleName
            false
        }
    }

    fun initStandbyEngines(): Boolean {
        if (!modelManager.areAllModelsReady()) {
            lastError = "Models not ready"
            return false
        }
        return try {
            modelManager.ensureKeywordsFile()
            initKws()
            initVad()
            initSpeakerVerification()
            keywordSpotter != null && vad != null && speakerExtractor != null
        } catch (t: Throwable) {
            Log.e(TAG, "initStandbyEngines failed", t)
            lastError = t.message ?: t.javaClass.simpleName
            false
        }
    }

    fun prewarmWhisper(): Boolean = ensureWhisperInitialized()

    private fun ensureWhisperInitialized(): Boolean {
        if (whisperRecognizer != null) return true
        return try {
            initWhisper()
            whisperRecognizer != null
        } catch (t: Throwable) {
            Log.e(TAG, "initWhisper failed", t)
            lastError = t.message ?: t.javaClass.simpleName
            false
        }
    }

    private fun initKws() {
        if (keywordSpotter != null) return
        val config = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = modelManager.modelFile("kws/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx").absolutePath,
                    decoder = modelManager.modelFile("kws/decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx").absolutePath,
                    joiner = modelManager.modelFile("kws/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx").absolutePath,
                ),
                tokens = modelManager.modelFile("kws/tokens.txt").absolutePath,
                numThreads = 2,
                provider = "cpu",
                modelType = "zipformer2",
            ),
            keywordsFile = modelManager.modelFile("kws/keywords.txt").absolutePath,
            keywordsScore = 2.6f,
            keywordsThreshold = 0.04f,
            numTrailingBlanks = 0,
        )
        keywordSpotter = KeywordSpotter(config = config)
        kwsStream = keywordSpotter?.createStream()
    }

    private fun initVad() {
        if (vad != null) return
        val config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = modelManager.modelFile("vad/silero_vad.onnx").absolutePath,
                threshold = 0.28f,
                minSilenceDuration = 0.35f,
                minSpeechDuration = 0.08f,
                windowSize = 512,
                maxSpeechDuration = 12.0f,
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
            provider = "cpu",
        )
        vad = Vad(config = config)
    }

    private fun initSpeakerVerification() {
        if (speakerExtractor != null) return
        val config = SpeakerEmbeddingExtractorConfig(
            model = modelManager.modelFile("speaker/campplus.onnx").absolutePath,
            numThreads = 2,
            provider = "cpu",
        )
        val extractor = SpeakerEmbeddingExtractor(config = config)
        speakerExtractor = extractor
        val manager = SpeakerEmbeddingManager(extractor.dim())
        speakerManager = manager
        ownerStore.loadEmbedding()?.let { emb ->
            manager.add(OWNER_NAME, emb)
        }
    }

    fun setAsrLanguage(langCode: String) {
        val normalized = when (langCode.trim().lowercase()) {
            "ta", "hi", "kn", "en" -> langCode.trim().lowercase()
            else -> "en"
        }
        if (asrLanguage != normalized) {
            asrLanguage = normalized
            try { whisperRecognizer?.release() } catch (_: Throwable) {}
            whisperRecognizer = null
            Log.i(TAG, "Whisper ASR language set to '$asrLanguage'")
        }
    }

    private fun initWhisper() {
        if (whisperRecognizer != null) return
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = modelManager.modelFile("whisper/base-encoder.int8.onnx").absolutePath,
                    decoder = modelManager.modelFile("whisper/base-decoder.int8.onnx").absolutePath,
                    language = asrLanguage,
                    task = "transcribe",
                    tailPaddings = 1000,
                ),
                tokens = modelManager.modelFile("whisper/base-tokens.txt").absolutePath,
                numThreads = 4,
                provider = "cpu",
                modelType = "whisper",
            ),
        )
        whisperRecognizer = OfflineRecognizer(config = config)
    }

    fun feedKws(samples: FloatArray): String? {
        val kws = keywordSpotter ?: return null
        val stream = kwsStream ?: return null
        return try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            while (kws.isReady(stream)) {
                kws.decode(stream)
            }
            val result = kws.getResult(stream)
            if (result.keyword.isNotBlank()) {
                kws.reset(stream)
                result.keyword.trim()
            } else {
                null
            }
        } catch (t: Throwable) {
            Log.e(TAG, "feedKws error", t)
            null
        }
    }

    fun resetKwsStream() {
        try {
            val kws = keywordSpotter ?: return
            val stream = kwsStream ?: return
            kws.reset(stream)
        } catch (_: Throwable) {
        }
    }

    fun resetVad() {
        try {
            vad?.reset()
        } catch (_: Throwable) {
        }
    }

    fun isLiveSpeechDetected(samples: FloatArray): Boolean {
        val vadEngine = vad ?: return false
        return try {
            val windowSize = 512
            var idx = 0
            var detected = false
            while (idx + windowSize <= samples.size) {
                vadEngine.acceptWaveform(samples.copyOfRange(idx, idx + windowSize))
                if (vadEngine.isSpeechDetected()) {
                    detected = true
                }
                while (!vadEngine.empty()) {
                    vadEngine.pop()
                }
                idx += windowSize
            }
            detected
        } catch (_: Throwable) {
            false
        }
    }

    fun extractSpeechWithSileroVad(samples: FloatArray): FloatArray {
        val vadEngine = vad ?: return FloatArray(0)
        return try {
            vadEngine.reset()
            val windowSize = 512
            var idx = 0
            while (idx + windowSize <= samples.size) {
                vadEngine.acceptWaveform(samples.copyOfRange(idx, idx + windowSize))
                idx += windowSize
            }
            vadEngine.flush()

            val speechChunks = ArrayList<Float>(samples.size)
            while (!vadEngine.empty()) {
                val segment = vadEngine.front()
                vadEngine.pop()
                for (s in segment.samples) {
                    speechChunks.add(s)
                }
            }
            if (speechChunks.isEmpty()) FloatArray(0) else speechChunks.toFloatArray()
        } catch (t: Throwable) {
            Log.e(TAG, "extractSpeechWithSileroVad error", t)
            FloatArray(0)
        }
    }

    /**
     * Normalizes quiet voiced audio safely and adds brief silence padding around
     * VAD-trimmed speech so Whisper Base never chops boundary phonemes or hallucinates.
     */
    fun prepareForWhisper(speechSamples: FloatArray): FloatArray {
        if (speechSamples.size < MIN_ASR_SAMPLES) return FloatArray(0)

        var peak = 0f
        for (s in speechSamples) {
            val a = abs(s)
            if (a > peak) peak = a
        }
        val gain = if (peak in 0.0015f..0.35f) {
            (0.55f / peak).coerceAtMost(8.0f)
        } else {
            1.0f
        }

        val leadPad = 3200  // 200ms @ 16kHz
        val trailPad = 4800 // 300ms @ 16kHz
        val out = FloatArray(leadPad + speechSamples.size + trailPad)
        for (i in speechSamples.indices) {
            out[leadPad + i] = (speechSamples[i] * gain).coerceIn(-0.98f, 0.98f)
        }
        return out
    }

    fun hasOwnerProfile(): Boolean =
        ownerStore.hasProfile() && speakerManager?.contains(OWNER_NAME) == true

    fun computeSpeakerEmbedding(samples: FloatArray, minSamples: Int = MIN_SPEECH_SAMPLES): FloatArray? {
        val speech = extractSpeechWithSileroVad(samples)
        return computeSpeakerEmbeddingFromSpeech(speech, minSamples)
    }

    private fun normalizeSpeechGain(speechSamples: FloatArray): FloatArray {
        var peak = 0f
        for (s in speechSamples) {
            val a = abs(s)
            if (a > peak) peak = a
        }
        if (peak < 0.001f || peak >= 0.45f) return speechSamples
        val gain = (0.55f / peak).coerceAtMost(10.0f)
        return FloatArray(speechSamples.size) { i ->
            (speechSamples[i] * gain).coerceIn(-0.98f, 0.98f)
        }
    }

    fun computeSpeakerEmbeddingFromSpeech(speech: FloatArray, minSamples: Int = MIN_SPEECH_SAMPLES): FloatArray? {
        return try {
            if (speech.size < minSamples) {
                lastError = "Not enough usable speech (${speech.size} samples)"
                return null
            }
            val boosted = normalizeSpeechGain(speech)
            val extractor = speakerExtractor ?: return null
            val stream = extractor.createStream()
            stream.acceptWaveform(boosted, SAMPLE_RATE)
            stream.inputFinished()
            if (!extractor.isReady(stream)) {
                stream.release()
                lastError = "Speaker extractor not ready"
                return null
            }
            val embedding = extractor.compute(stream)
            stream.release()
            embedding
        } catch (t: Throwable) {
            Log.e(TAG, "computeSpeakerEmbeddingFromSpeech error", t)
            lastError = t.message ?: t.javaClass.simpleName
            null
        }
    }

    fun enrollOwnerFromThreeEmbeddings(embeddings: List<FloatArray>): Boolean {
        if (embeddings.size != 3) return false
        val pairs = listOf(0 to 1, 1 to 2, 0 to 2)
        for ((i, j) in pairs) {
            val sim = cosineSimilarity(embeddings[i], embeddings[j])
            Log.i(TAG, "Enrollment sample pair ($i,$j) cosine similarity=$sim")
            if (sim < ENROLL_CONSISTENCY_THRESHOLD) {
                lastError = "Voice samples were inconsistent (score ${String.format("%.2f", sim)}). Speak naturally."
                return false
            }
        }
        val dim = embeddings[0].size
        val centroid = FloatArray(dim)
        for (emb in embeddings) {
            for (d in 0 until dim) centroid[d] += emb[d]
        }
        var norm = 0.0
        for (d in 0 until dim) norm += centroid[d] * centroid[d]
        val invNorm = (1.0 / sqrt(norm).coerceAtLeast(1e-9)).toFloat()
        for (d in 0 until dim) centroid[d] *= invNorm

        val manager = speakerManager ?: return false
        manager.remove(OWNER_NAME)
        val added = manager.add(OWNER_NAME, centroid)
        if (added) {
            ownerStore.saveEmbedding(centroid)
        }
        return added
    }

    fun verifyOwnerWithScore(
        speechSamples: FloatArray,
        minSamples: Int = MIN_SPEECH_SAMPLES,
        threshold: Float = SPEAKER_THRESHOLD
    ): SpeakerVerifyResult {
        val manager = speakerManager ?: return SpeakerVerifyResult(false, 0f)
        if (!manager.contains(OWNER_NAME)) return SpeakerVerifyResult(false, 0f)
        if (speechSamples.size < minSamples) {
            Log.i(TAG, "verifyOwner skipped: too short (${speechSamples.size} < $minSamples)")
            return SpeakerVerifyResult(false, 0f)
        }

        return try {
            val boosted = normalizeSpeechGain(speechSamples)
            val extractor = speakerExtractor ?: return SpeakerVerifyResult(false, 0f)
            val stream = extractor.createStream()
            stream.acceptWaveform(boosted, SAMPLE_RATE)
            stream.inputFinished()
            if (!extractor.isReady(stream)) {
                stream.release()
                return SpeakerVerifyResult(false, 0f)
            }
            val embedding = extractor.compute(stream)
            stream.release()
            val verified = manager.verify(OWNER_NAME, embedding, threshold)
            val ownerEmb = ownerStore.loadEmbedding()
            val score = if (ownerEmb != null && ownerEmb.size == embedding.size) {
                cosineSimilarity(ownerEmb, embedding)
            } else {
                0f
            }
            Log.i(TAG, "CAM++ verifyOwner=$verified score=$score threshold=$threshold samples=${speechSamples.size}")
            SpeakerVerifyResult(verified, score)
        } catch (t: Throwable) {
            Log.e(TAG, "verifyOwner error", t)
            SpeakerVerifyResult(false, 0f)
        }
    }

    fun verifyOwner(
        speechSamples: FloatArray,
        minSamples: Int = MIN_SPEECH_SAMPLES
    ): Boolean = verifyOwnerWithScore(speechSamples, minSamples).verified

    fun transcribeCommand(speechSamples: FloatArray): String {
        val prepared = prepareForWhisper(speechSamples)
        if (prepared.isEmpty()) {
            Log.i(TAG, "Skipping Whisper: speech shorter than 0.6s (${speechSamples.size} samples)")
            return ""
        }
        if (!ensureWhisperInitialized()) return ""
        val recognizer = whisperRecognizer ?: return ""
        return try {
            val stream = recognizer.createStream()
            stream.acceptWaveform(prepared, SAMPLE_RATE)
            recognizer.decode(stream)
            val raw = recognizer.getResult(stream).text.trim()
            stream.release()
            postProcessTranscript(raw)
        } catch (t: Throwable) {
            Log.e(TAG, "transcribeCommand error", t)
            ""
        }
    }

    private fun postProcessTranscript(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        val lower = trimmed.lowercase()
        if (lower in HALLUCINATIONS || lower.startsWith("[") && lower.endsWith("]") ||
            lower.startsWith("(") && lower.endsWith(")")
        ) {
            Log.i(TAG, "Filtered Whisper hallucination: '$trimmed'")
            return ""
        }
        return trimmed
            .replace(Regex("""\b(?:hisaab|hisab|he\s+sub|his\s+app|he's\s+up|is\s+up|hesab|hisap)\b""", RegexOption.IGNORE_CASE), "Hisab")
    }

    fun isWakePhraseInTranscript(transcript: String): Boolean {
        val lower = transcript.trim().lowercase()
        if (lower.isBlank()) return false
        if (lower.contains("ஹிசாப்") || lower.contains("ஹிஸாப்") ||
            lower.contains("இசாப்") || lower.contains("ஈசாப்") ||
            lower.contains("எசாப்") || lower.contains("ஹிசா") ||
            lower.contains("हिसाब") || lower.contains("हिसब") ||
            lower.contains("इसाब") || lower.contains("इसब") ||
            lower.contains("ಹಿಸಾಬ್") || lower.contains("ಇಸಾಬ್") ||
            lower.contains("ಈಸಾಬ್")
        ) {
            return true
        }
        val norm = lower.replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        val words = norm.split(" ")
        return words.any {
            it in setOf("hisab", "hisaab", "hesab", "hisub", "isab", "esab", "hisap", "hisapp", "isabel")
        } || norm.contains("hi sab") ||
            norm.contains("hey sab") ||
            norm.contains("hello sab") ||
            norm.contains("hello his") ||
            norm.contains("his ab") ||
            norm.contains("he sab") ||
            norm.contains("he sub") ||
            norm.contains("his app") ||
            norm.contains("he is up") ||
            norm.contains("hey is up") ||
            norm.contains("he s up") ||
            norm.contains("is up") ||
            norm.contains("hey his")
    }

    /**
     * Checks whether the Whisper transcript for enrollment sample [sampleIndex]
     * matches the localized prompt phrase in [asrLanguage] (accepting both
     * Romanized Tanglish/Hinglish/Kanglish and native Whisper output).
     */
    fun matchesEnrollmentPhrase(sampleIndex: Int, transcript: String): Boolean {
        val trimmed = transcript.trim()
        if (trimmed.isBlank()) return false

        // Map common native script tokens to canonical concepts for robust matching
        val canonical = trimmed.lowercase()
            .replace("ஹே", "hey ").replace("ஹாய்", "hey ").replace("ஹிசாப்", "hisab ").replace("ஹிஸாப்", "hisab ")
            .replace("ஒரு", "one ").replace("காபி", "coffee ").replace("காஃபி", "coffee ")
            .replace("ஆட்", "add ").replace("சேர்", "add ").replace("போடு", "add ").replace("இருபது", "20 ").replace("ரூபாய்", "rupees ").replace("ருபீஸ்", "rupees ").replace("ரூபா", "rupees ")
            .replace("இன்னைக்கு", "today ").replace("மொத்த", "total ").replace("விற்பனை", "sales ").replace("சேல்ஸ்", "sales ").replace("டோட்டல்", "total ").replace("எவ்வளவு", "howmuch ")
            .replace("हे", "hey ").replace("हिसाब", "hisab ").replace("हिसब", "hisab ")
            .replace("एक", "one ").replace("कॉफी", "coffee ").replace("बीस", "20 ").replace("रुपये", "rupees ").replace("रुपीस", "rupees ").replace("ऐड", "add ")
            .replace("आज", "today ").replace("की", "").replace("कुल", "total ").replace("टोटल", "total ").replace("बिक्री", "sales ").replace("सेल्स", "sales ")
            .replace("ಹೇ", "hey ").replace("ಹಿಸಾಬ್", "hisab ")
            .replace("ಒಂದು", "one ").replace("ಕಾಫಿ", "coffee ").replace("ಇಪ್ಪತ್ತು", "20 ").replace("ರೂಪಾಯಿ", "rupees ").replace("ಆಡ್", "add ")
            .replace("ಇಂದಿನ", "today ").replace("ಇವತ್ತು", "today ").replace("ಒಟ್ಟು", "total ").replace("ಮಾರಾಟ", "sales ").replace("ಸೇಲ್ಸ್", "sales ")

        val norm = canonical.replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        val words = norm.split(" ").filter { it.isNotBlank() }.toSet()

        val hasHisab = words.any {
            it in setOf(
                "hisab", "hisaab", "hesab", "hisub", "isab", "hisap",
                "hisapp", "isabel", "sab", "saab", "sub", "his"
            )
        } || norm.contains("hi sab") ||
            norm.contains("his ab") ||
            norm.contains("he sab") ||
            norm.contains("he sub") ||
            norm.contains("his app") ||
            norm.contains("is up") ||
            norm.contains("he is up")

        return when (sampleIndex) {
            // Phrase 1: "Hey Hisab"
            0 -> hasHisab || (words.any { it in setOf("hey", "hi", "hay", "hello") } && words.size in 2..4)
            // Phrase 2: localized "Hey Hisab, one coffee twenty rupees"
            1 -> {
                val contentHits = listOf(
                    words.any { it in setOf("one", "1", "oru", "ek", "ondu", "won", "want") },
                    words.any { it in setOf("coffee", "kapi", "kaapi", "cofee", "copy", "koffee") },
                    words.any { it in setOf("add", "ad", "had", "at", "podu", "pannu", "poda") },
                    words.any { it in setOf("twenty", "20", "twenties", "irupathu", "iruvathu", "bees", "ippattu") },
                    words.any { it in setOf("rupees", "rupee", "rs", "ruppes", "rooba", "roopayi") }
                ).count { it }
                (hasHisab && contentHits >= 1) || contentHits >= 2
            }
            // Phrase 3: localized "Today total sales"
            else -> {
                val contentHits = listOf(
                    words.any { it in setOf("today", "todays", "innaiku", "inniku", "aaj", "indina", "ivattu", "indu") },
                    words.any { it in setOf("total", "totle", "motham", "mottham", "ottu", "kul", "evlo", "howmuch") },
                    words.any { it in setOf("sales", "sale", "sell", "sells", "virpanai", "maarata", "bikri") }
                ).count { it }
                contentHits >= 2 || (words.any { it in setOf("sales", "sale", "bikri", "maarata", "virpanai") } && words.size >= 2)
            }
        }
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom <= 1e-9) 0f else (dot / denom).toFloat()
    }

    fun release() {
        try { kwsStream?.release() } catch (_: Throwable) {}
        kwsStream = null
        try { keywordSpotter?.release() } catch (_: Throwable) {}
        keywordSpotter = null
        try { vad?.release() } catch (_: Throwable) {}
        vad = null
        try { speakerExtractor?.release() } catch (_: Throwable) {}
        speakerExtractor = null
        try { speakerManager?.release() } catch (_: Throwable) {}
        speakerManager = null
        try { whisperRecognizer?.release() } catch (_: Throwable) {}
        whisperRecognizer = null
    }
}
