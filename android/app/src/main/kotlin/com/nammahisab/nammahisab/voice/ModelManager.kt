package com.nammahisab.nammahisab.voice

import android.content.Context
import android.os.Environment
import android.util.Log
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class ModelSpec(
    val relativePath: String,
    val url: String,
    val expectedSize: Long,
    val sha256: String
)

/**
 * Manages offline AI model files outside the APK in context.filesDir/models/.
 * Supports resumable HTTP downloads (with redirect handling + official GitHub tar.bz2 extraction),
 * SHA-256 integrity verification, and developer local import.
 */
class ModelManager(private val context: Context) {
    val modelsDir: File = File(context.filesDir, "models")
    val defaultImportDir: File = File(context.getExternalFilesDir(null), "models_import")

    var lastError: String? = null
        private set

    companion object {
        private const val TAG = "ModelManager"

        private const val KWS_ARCHIVE_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2"
        private const val KWS_ARCHIVE_SIZE = 17626723L

        private const val WHISPER_ARCHIVE_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.tar.bz2"
        private const val WHISPER_ARCHIVE_SIZE = 207557382L

        val REQUIRED_MODELS = listOf(
            ModelSpec(
                relativePath = "kws/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                url = KWS_ARCHIVE_URL,
                expectedSize = 4807159L,
                sha256 = "1e721676515bcd42a186979733981213c66c80db680e1cc582dfedf3be76e678"
            ),
            ModelSpec(
                relativePath = "kws/decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                url = KWS_ARCHIVE_URL,
                expectedSize = 277985L,
                sha256 = "e40ff43297abe815e8898494c17e71bba2152d9d40fa3eb803f75d0f7533329a"
            ),
            ModelSpec(
                relativePath = "kws/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                url = KWS_ARCHIVE_URL,
                expectedSize = 163380L,
                sha256 = "eae9da0c7e1e6c6a3f4cc42d167899c388f6c6701b94cb96320e4f55df79624c"
            ),
            ModelSpec(
                relativePath = "kws/tokens.txt",
                url = KWS_ARCHIVE_URL,
                expectedSize = 5006L,
                sha256 = "fd2ded4050a55d2b1578870ba8697d02371980217806b7558bd0a5cc60f3ba53"
            ),
            ModelSpec(
                relativePath = "kws/bpe.model",
                url = KWS_ARCHIVE_URL,
                expectedSize = 244837L,
                sha256 = "c8a2a0129c4ab8e463164c142f82d25649661b122c8cd0b7aab5c9e80b90ad24"
            ),
            ModelSpec(
                relativePath = "speaker/campplus.onnx",
                url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx",
                expectedSize = 28281139L,
                sha256 = "e6af4d4c444f3dab01d991bb9b7d5af98eb979e329f6c8880a19d5553561ed25"
            ),
            ModelSpec(
                relativePath = "vad/silero_vad.onnx",
                url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
                expectedSize = 643854L,
                sha256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"
            ),
            ModelSpec(
                relativePath = "whisper/base-encoder.int8.onnx",
                url = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-encoder.int8.onnx",
                expectedSize = 29120534L,
                sha256 = "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11"
            ),
            ModelSpec(
                relativePath = "whisper/base-decoder.int8.onnx",
                url = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-decoder.int8.onnx",
                expectedSize = 130672026L,
                sha256 = "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d"
            ),
            ModelSpec(
                relativePath = "whisper/base-tokens.txt",
                url = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-tokens.txt",
                expectedSize = 816730L,
                sha256 = "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"
            )
        )
    }

    fun modelFile(relativePath: String): File = File(modelsDir, relativePath)

    fun ensureKeywordsFile(): File {
        val target = modelFile("kws/keywords.txt")
        target.parentFile?.mkdirs()
        context.assets.open("models/kws/keywords.txt").use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output)
            }
        }
        return target
    }

    fun areAllModelsReady(): Boolean {
        ensureKeywordsFile()
        return REQUIRED_MODELS.all { isSpecValid(it, verifyHash = false) }
    }

    fun verifyAllIntegrity(): Boolean {
        ensureKeywordsFile()
        return REQUIRED_MODELS.all { isSpecValid(it, verifyHash = true) }
    }

    private fun isSpecValid(spec: ModelSpec, verifyHash: Boolean): Boolean {
        val file = modelFile(spec.relativePath)
        if (!file.exists() || file.length() != spec.expectedSize) return false
        if (!verifyHash || spec.sha256.isEmpty()) return true
        return sha256(file) == spec.sha256
    }

    fun totalBytes(): Long = REQUIRED_MODELS.sumOf { it.expectedSize }

    fun downloadedBytes(): Long = REQUIRED_MODELS.sumOf { spec ->
        val file = modelFile(spec.relativePath)
        val part = File(file.parentFile, "${file.name}.part")
        when {
            file.exists() && file.length() == spec.expectedSize -> file.length()
            part.exists() -> part.length().coerceAtMost(spec.expectedSize)
            else -> 0L
        }
    }

    /**
     * Imports models from a local developer directory (e.g. pushed via adb)
     * without re-downloading. Searches common developer paths if [sourceDir]
     * is missing, and verifies SHA-256 for every imported file.
     */
    fun importFromDirectory(
        sourceDir: File = defaultImportDir,
        onProgress: (fileName: String, progress: Double) -> Unit = { _, _ -> }
    ): Boolean {
        lastError = null
        ensureKeywordsFile()

        if (verifyAllIntegrity()) {
            onProgress("All models ready", 1.0)
            return true
        }

        val resolvedDir = findImportSourceDir(sourceDir)
        if (resolvedDir == null) {
            lastError = "Models not found in ${sourceDir.absolutePath}. Push models_bundle there or tap Download."
            return false
        }

        val total = REQUIRED_MODELS.size
        REQUIRED_MODELS.forEachIndexed { idx, spec ->
            if (isSpecValid(spec, verifyHash = true)) {
                onProgress(spec.relativePath, (idx + 1).toDouble() / total)
                return@forEachIndexed
            }
            val src = resolveSourceFile(resolvedDir, spec.relativePath)
            if (src == null || !src.exists()) {
                lastError = "Missing ${spec.relativePath} in ${resolvedDir.absolutePath}"
                return false
            }
            val dst = modelFile(spec.relativePath)
            dst.parentFile?.mkdirs()
            src.inputStream().use { input ->
                FileOutputStream(dst).use { output ->
                    input.copyTo(output)
                }
            }
            if (spec.sha256.isNotEmpty() && sha256(dst) != spec.sha256) {
                dst.delete()
                lastError = "Checksum mismatch while importing ${spec.relativePath}"
                return false
            }
            onProgress(spec.relativePath, (idx + 1).toDouble() / total)
        }
        return true
    }

    private fun findImportSourceDir(primary: File): File? {
        val candidates = listOf(
            primary,
            File(primary, "models_bundle"),
            defaultImportDir,
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "models_bundle"),
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "NammaHisabModels"),
            File(Environment.getExternalStorageDirectory(), "NammaHisab/models_bundle")
        )
        return candidates.firstOrNull { dir ->
            dir.exists() && dir.isDirectory && (dir.listFiles()?.isNotEmpty() == true)
        }
    }

    private fun resolveSourceFile(baseDir: File, relativePath: String): File? {
        val direct = File(baseDir, relativePath)
        if (direct.exists()) return direct
        val nested = File(File(baseDir, "models_bundle"), relativePath)
        if (nested.exists()) return nested
        val flat = File(baseDir, File(relativePath).name)
        if (flat.exists()) return flat
        return null
    }

    /**
     * Downloads only missing or corrupted models using official GitHub Release archives
     * and resumable HTTP downloads with manual redirect following and SHA-256 verification.
     */
    fun downloadMissingModels(
        onProgress: (fileName: String, overallProgress: Double) -> Unit
    ): Boolean {
        lastError = null
        ensureKeywordsFile()
        val totalAll = totalBytes().toDouble()

        val kwsSpecs = REQUIRED_MODELS.filter { it.relativePath.startsWith("kws/") }
        if (kwsSpecs.any { !isSpecValid(it, verifyHash = true) }) {
            val ok = downloadAndExtractTarBz2(
                label = "KWS Zipformer bundle",
                url = KWS_ARCHIVE_URL,
                expectedArchiveSize = KWS_ARCHIVE_SIZE,
                specs = kwsSpecs,
                progressFloor = 0.0,
                progressWeight = 0.05,
                onProgress = onProgress
            )
            if (!ok) return false
        }

        val standaloneSpecs = REQUIRED_MODELS.filter {
            it.relativePath.startsWith("speaker/") || it.relativePath.startsWith("vad/")
        }
        for (spec in standaloneSpecs) {
            if (isSpecValid(spec, verifyHash = true)) {
                onProgress(spec.relativePath, (downloadedBytes().toDouble() / totalAll).coerceIn(0.0, 1.0))
                continue
            }
            if (!downloadSingleSpec(spec, totalAll, onProgress)) return false
        }

        val whisperSpecs = REQUIRED_MODELS.filter { it.relativePath.startsWith("whisper/") }
        if (whisperSpecs.any { !isSpecValid(it, verifyHash = true) }) {
            var directOk = true
            for (spec in whisperSpecs) {
                if (isSpecValid(spec, verifyHash = true)) continue
                if (!downloadSingleSpec(spec, totalAll, onProgress)) {
                    directOk = false
                    break
                }
            }
            if (!directOk) {
                Log.w(TAG, "Whisper direct download failed ($lastError), falling back to GitHub tar.bz2")
                lastError = null
                val archiveOk = downloadAndExtractTarBz2(
                    label = "Whisper Tiny bundle",
                    url = WHISPER_ARCHIVE_URL,
                    expectedArchiveSize = WHISPER_ARCHIVE_SIZE,
                    specs = whisperSpecs,
                    progressFloor = 0.25,
                    progressWeight = 0.75,
                    onProgress = onProgress
                )
                if (!archiveOk) return false
            }
        }

        if (!verifyAllIntegrity()) {
            if (lastError == null) lastError = "Model integrity check failed after download."
            return false
        }
        onProgress("Verified all offline models", 1.0)
        return true
    }

    private fun downloadSingleSpec(
        spec: ModelSpec,
        totalAll: Double,
        onProgress: (fileName: String, overallProgress: Double) -> Unit
    ): Boolean {
        val target = modelFile(spec.relativePath)
        target.parentFile?.mkdirs()
        val partFile = File(target.parentFile, "${target.name}.part")

        val ok = downloadResumable(spec.url, spec.expectedSize, partFile) {
            onProgress(spec.relativePath, (downloadedBytes().toDouble() / totalAll).coerceIn(0.0, 1.0))
        }
        if (!ok) {
            if (lastError == null) lastError = "Failed downloading ${spec.relativePath}"
            return false
        }

        if (partFile.length() != spec.expectedSize) {
            partFile.delete()
            lastError = "Incomplete size for ${spec.relativePath} (${partFile.length()} != ${spec.expectedSize})"
            return false
        }
        if (spec.sha256.isNotEmpty() && sha256(partFile) != spec.sha256) {
            partFile.delete()
            lastError = "Checksum mismatch for ${spec.relativePath}"
            return false
        }
        if (target.exists()) target.delete()
        if (!partFile.renameTo(target)) {
            partFile.copyTo(target, overwrite = true)
            partFile.delete()
        }
        onProgress(spec.relativePath, (downloadedBytes().toDouble() / totalAll).coerceIn(0.0, 1.0))
        return true
    }

    private fun downloadAndExtractTarBz2(
        label: String,
        url: String,
        expectedArchiveSize: Long,
        specs: List<ModelSpec>,
        progressFloor: Double,
        progressWeight: Double,
        onProgress: (fileName: String, overallProgress: Double) -> Unit
    ): Boolean {
        modelsDir.mkdirs()
        val archivePart = File(modelsDir, "${label.replace(' ', '_').lowercase()}.tar.bz2.part")
        val ok = downloadResumable(url, expectedArchiveSize, archivePart) { downloaded ->
            val frac = if (expectedArchiveSize > 0) {
                (downloaded.toDouble() / expectedArchiveSize.toDouble()).coerceIn(0.0, 1.0)
            } else {
                0.5
            }
            onProgress(label, (progressFloor + frac * progressWeight).coerceIn(0.0, 0.99))
        }
        if (!ok) {
            if (lastError == null) lastError = "Failed downloading $label"
            return false
        }

        val wantedByFilename = specs.associateBy { File(it.relativePath).name }
        val extracted = mutableSetOf<String>()

        return try {
            onProgress("Extracting $label...", (progressFloor + progressWeight).coerceIn(0.0, 0.99))
            BufferedInputStream(archivePart.inputStream(), 32768).use { fileIn ->
                BZip2CompressorInputStream(fileIn).use { bzIn ->
                    TarArchiveInputStream(bzIn).use { tarIn ->
                        while (true) {
                            val entry = tarIn.nextEntry ?: break
                            if (entry.isDirectory) continue
                            val entryFileName = File(entry.name).name
                            val spec = wantedByFilename[entryFileName] ?: continue
                            val dst = modelFile(spec.relativePath)
                            dst.parentFile?.mkdirs()
                            val tmp = File(dst.parentFile, "${dst.name}.tmp")
                            FileOutputStream(tmp).use { out ->
                                val buf = ByteArray(16384)
                                var remaining = entry.size
                                while (remaining > 0) {
                                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                                    val n = tarIn.read(buf, 0, toRead)
                                    if (n <= 0) break
                                    out.write(buf, 0, n)
                                    remaining -= n
                                }
                            }
                            if (spec.sha256.isNotEmpty() && sha256(tmp) != spec.sha256) {
                                tmp.delete()
                                lastError = "Checksum mismatch after extracting ${spec.relativePath}"
                                return false
                            }
                            if (dst.exists()) dst.delete()
                            if (!tmp.renameTo(dst)) {
                                tmp.copyTo(dst, overwrite = true)
                                tmp.delete()
                            }
                            extracted.add(spec.relativePath)
                        }
                    }
                }
            }
            archivePart.delete()
            if (extracted.size != specs.size) {
                val missing = specs.map { it.relativePath }.filterNot { it in extracted }
                lastError = "Missing files in $label archive: ${missing.joinToString(", ")}"
                false
            } else {
                true
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Archive extraction failed for $label", t)
            archivePart.delete()
            lastError = "Failed extracting $label: ${t.message}"
            false
        }
    }

    private fun downloadResumable(
        urlStr: String,
        expectedSize: Long,
        partFile: File,
        onBytes: (downloadedSoFar: Long) -> Unit
    ): Boolean {
        for (attempt in 1..3) {
            var existingBytes = if (partFile.exists()) partFile.length() else 0L
            if (expectedSize > 0 && existingBytes >= expectedSize) {
                partFile.delete()
                existingBytes = 0L
            }

            var conn: HttpURLConnection? = null
            try {
                conn = openFollowingRedirects(urlStr, existingBytes)
                val code = conn.responseCode
                if (code == 416) {
                    // Range invalid (e.g. partial file stale) -> restart cleanly
                    partFile.delete()
                    conn.disconnect()
                    continue
                }
                if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                    lastError = "HTTP $code downloading ${URL(urlStr).path.substringAfterLast('/')}"
                    Log.w(TAG, "$lastError (attempt $attempt)")
                    continue
                }

                val append = code == HttpURLConnection.HTTP_PARTIAL
                if (!append && partFile.exists()) {
                    partFile.delete()
                }

                var totalWritten = if (append) existingBytes else 0L
                conn.inputStream.use { input ->
                    FileOutputStream(partFile, append).use { output ->
                        val buf = ByteArray(16384)
                        var sinceNotify = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            totalWritten += n
                            sinceNotify += n
                            if (sinceNotify >= 262144L) {
                                sinceNotify = 0L
                                onBytes(totalWritten)
                            }
                        }
                    }
                }
                onBytes(totalWritten)
                return true
            } catch (t: Throwable) {
                Log.w(TAG, "Download error (attempt $attempt) for $urlStr", t)
                lastError = t.message ?: t.javaClass.simpleName
            } finally {
                conn?.disconnect()
            }
        }
        return false
    }

    private fun openFollowingRedirects(initialUrl: String, rangeStartBytes: Long): HttpURLConnection {
        var currentUrl = initialUrl
        for (hop in 0..6) {
            val url = URL(currentUrl)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000
                readTimeout = 45000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "NammaHisab/1.0 (Android)")
                if (rangeStartBytes > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStartBytes-")
                }
            }
            conn.connect()
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect $code without Location header")
                }
                currentUrl = URL(url, location).toString()
                continue
            }
            return conn
        }
        throw IllegalStateException("Too many redirects for $initialUrl")
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16384)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
