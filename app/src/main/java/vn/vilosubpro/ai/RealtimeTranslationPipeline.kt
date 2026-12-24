package vn.vilosubpro.ai

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

interface PipelineListener {
    fun onStatus(message: String)
    fun onTranscript(segment: TranscriptSegment)
    fun onTranslation(result: TranslationResult)
    fun onError(message: String)
}

/**
 * Bounded pipeline skeleton. The AudioPlaybackCapture service can feed PCM frames into
 * submitAudioFrame(). Queue overflow drops the oldest frame to bound memory and latency.
 */
class RealtimeTranslationPipeline(
    private val stt: HybridSpeechRouter,
    private val translator: HybridTranslationRouter,
    private val targetLanguage: () -> String,
    private val sourceLanguage: () -> String?,
    private val listener: PipelineListener,
    queueCapacity: Int = 24
) {
    private val queue = ArrayBlockingQueue<AudioFrame>(queueCapacity)
    private val running = AtomicBoolean(false)
    private val ids = AtomicLong(1L)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val segmenter = SilenceSegmenter()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        listener.onStatus("Pipeline đã khởi động; chờ PCM frames và provider.")
        scope.launch {
            while (running.get() || queue.isNotEmpty()) {
                val frame = try {
                    queue.poll(250, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    null
                }
                if (frame == null) {
                    if (!running.get() && queue.isEmpty()) {
                        try {
                            val finalFrames = segmenter.flush()
                            if (finalFrames.isNotEmpty()) process(finalFrames)
                        } catch (e: Exception) {
                            listener.onError(e.message ?: "Không xử lý được đoạn âm thanh cuối.")
                        }
                        break
                    }
                    continue
                }
                try {
                    val segments = segmenter.push(frame)
                    for (frames in segments) process(frames)
                } catch (e: Exception) {
                    listener.onError(e.message ?: "Lỗi pipeline")
                }
            }
            listener.onStatus("Pipeline đã dừng sau khi xử lý hết dữ liệu đang chờ.")
        }
    }

    fun submitAudioFrame(frame: AudioFrame) {
        if (!running.get()) return
        if (!queue.offer(frame)) {
            queue.poll()
            if (!queue.offer(frame)) listener.onError("PCM queue đầy; đã bỏ frame cũ để giới hạn độ trễ.")
        }
    }

    private suspend fun process(frames: List<AudioFrame>) {
        val transcript = stt.transcribe(frames, sourceLanguage())
        val numbered = transcript.copy(id = ids.getAndIncrement())
        listener.onTranscript(numbered)
        val result = translator.translate(numbered.text, numbered.sourceLanguage, targetLanguage())
            .copy(segmentId = numbered.id)
        listener.onTranslation(result)
    }

    fun stop() {
        // Drain queued PCM and flush the last partial speech segment before exiting.
        running.set(false)
    }
}
