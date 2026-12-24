package vn.vilosubpro.ai

import kotlin.math.sqrt

/**
 * Bounded RMS-based segmenter. This is deliberately labelled a heuristic, not production VAD.
 * Keeps a short pre-roll, ignores leading silence, closes after trailing silence, and caps
 * segment duration/memory. Real deployment should replace this with WebRTC VAD or an equivalent.
 */
class SilenceSegmenter(
    private val silenceRmsThreshold: Int = 420,
    private val silenceDurationMs: Long = 650,
    private val maxSegmentMs: Long = 12_000,
    private val preRollMs: Long = 180,
    private val maxBufferedSamples: Int = 16_000 * 13
) {
    private val preRoll = ArrayDeque<AudioFrame>()
    private val current = ArrayList<Short>(16_000 * 4)
    private var segmentStartedAt = 0L
    private var lastVoiceAt = 0L
    private var activeSampleRate = 16_000

    fun push(frame: AudioFrame): List<List<AudioFrame>> {
        if (frame.samples.isEmpty()) return emptyList()
        activeSampleRate = frame.sampleRate
        val voiced = rms(frame.samples) >= silenceRmsThreshold
        val frameDurationMs = (frame.samples.size * 1000L / frame.sampleRate).coerceAtLeast(1L)

        if (current.isEmpty()) {
            preRoll.addLast(frame)
            trimPreRoll(frame.capturedAtMs)
            if (!voiced) return emptyList()

            segmentStartedAt = preRoll.firstOrNull()?.capturedAtMs ?: frame.capturedAtMs
            while (preRoll.isNotEmpty()) {
                append(preRoll.removeFirst().samples)
            }
            lastVoiceAt = frame.capturedAtMs
            return emptyList()
        }

        append(frame.samples)
        if (voiced) lastVoiceAt = frame.capturedAtMs

        val elapsed = frame.capturedAtMs - segmentStartedAt
        val trailingSilence = frame.capturedAtMs - lastVoiceAt
        if (trailingSilence >= silenceDurationMs || elapsed >= maxSegmentMs ||
            current.size >= maxBufferedSamples) {
            val samples = current.toShortArray()
            current.clear()
            val result = listOf(AudioFrame(samples, activeSampleRate, frame.capturedAtMs))
            segmentStartedAt = 0L
            lastVoiceAt = 0L
            preRoll.clear()
            return listOf(result)
        }
        return emptyList()
    }

    fun flush(sampleRate: Int = activeSampleRate, nowMs: Long = System.currentTimeMillis()): List<AudioFrame> {
        if (current.isEmpty()) {
            preRoll.clear()
            return emptyList()
        }
        val result = AudioFrame(current.toShortArray(), sampleRate, nowMs)
        current.clear()
        preRoll.clear()
        segmentStartedAt = 0L
        lastVoiceAt = 0L
        return listOf(result)
    }

    private fun append(samples: ShortArray) {
        val remaining = maxBufferedSamples - current.size
        for (i in 0 until minOf(samples.size, remaining)) current.add(samples[i])
    }

    private fun trimPreRoll(nowMs: Long) {
        while (preRoll.isNotEmpty() &&
            nowMs - preRoll.first().capturedAtMs > preRollMs) {
            preRoll.removeFirst()
        }
    }

    private fun rms(samples: ShortArray): Int {
        var sum = 0.0
        for (sample in samples) {
            val value = sample.toDouble()
            sum += value * value
        }
        return sqrt(sum / samples.size).toInt()
    }
}
