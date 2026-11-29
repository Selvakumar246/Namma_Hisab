package com.nammahisab.nammahisab.voice

/**
 * Thread-safe circular buffer holding recent 16kHz mono float audio samples
 * so words spoken immediately after/during the wake phrase are not lost.
 */
class PreRollAudioBuffer(private val capacitySamples: Int = 24000) { // 1.5s @ 16kHz
    private val buffer = FloatArray(capacitySamples)
    private var writeIndex = 0
    private var size = 0

    @Synchronized
    fun write(samples: FloatArray) {
        for (sample in samples) {
            buffer[writeIndex] = sample
            writeIndex = (writeIndex + 1) % capacitySamples
            if (size < capacitySamples) {
                size++
            }
        }
    }

    @Synchronized
    fun snapshot(): FloatArray {
        val result = FloatArray(size)
        if (size == 0) return result
        val start = if (size < capacitySamples) 0 else writeIndex
        for (i in 0 until size) {
            result[i] = buffer[(start + i) % capacitySamples]
        }
        return result
    }

    @Synchronized
    fun clear() {
        writeIndex = 0
        size = 0
    }
}
