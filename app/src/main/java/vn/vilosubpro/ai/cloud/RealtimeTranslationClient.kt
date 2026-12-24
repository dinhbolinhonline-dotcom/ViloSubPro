package vn.vilosubpro.ai.cloud

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import okhttp3.*
import org.json.JSONObject
import vn.vilosubpro.ai.AudioFrame
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Realtime translation transport:
 * - Android playback capture arrives as 16 kHz PCM16 mono.
 * - Resamples in 200 ms windows to 24 kHz PCM16 mono.
 * - Streams to the authenticated ViloSub backend websocket.
 * - Plays returned translated PCM deltas through AudioTrack.
 *
 * OpenAI credentials never enter this class or the APK.
 */
class RealtimeTranslationClient(
    private val config: CloudBackendConfig,
    private val targetLanguage: String,
    private val playTranslatedAudio: Boolean,
    private val listener: Listener
) {
    interface Listener {
        fun onStatus(message: String)
        fun onTranslatedText(delta: String, complete: Boolean)
        fun onSourceText(delta: String)
        fun onError(message: String)
    }

    private val http = OkHttpClient.Builder()
        .pingInterval(java.time.Duration.ofSeconds(20))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private val active = AtomicBoolean(false)
    private val acceptingInput = AtomicBoolean(false)
    private val cleanupStarted = AtomicBoolean(false)
    private val playerExecutor = Executors.newSingleThreadExecutor()
    // Serialize all upstream writes. This prevents close racing ahead of queued PCM frames.
    // A bounded queue converts sustained network backpressure into a visible, controlled failure.
    private val senderExecutor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(25),
        ThreadPoolExecutor.AbortPolicy()
    )
    private val timeoutExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var audioTrack: AudioTrack? = null
    @Volatile private var drainTimeout: ScheduledFuture<*>? = null
    private val pendingInput = ArrayList<Short>(3200 * 2)
    private val inputLock = Any()
    private val inputSamplesPerChunk = 3200 // 200 ms @ 16 kHz

    fun connect() {
        config.validate()
        if (!active.compareAndSet(false, true)) return
        acceptingInput.set(true)
        val base = config.baseUrl.trimEnd('/')
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
        val lang = URLEncoder.encode(targetLanguage, "UTF-8")
        val request = Request.Builder()
            .url("$base/v1/realtime/translate?target_language=$lang")
            .header("Authorization", "Bearer ${config.bearerToken}")
            .build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                listener.onStatus("Realtime WebSocket đã kết nối; đang khởi tạo phiên dịch.")
                if (playTranslatedAudio) createPlayer()
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handleEvent(text)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                active.set(false)
                listener.onError("Realtime kết nối lỗi: ${t.message ?: "network failure"}")
                cancelDrainTimeout()
                senderExecutor.shutdownNow()
                finishPlayerAfterQueuedAudio()
                timeoutExecutor.shutdownNow()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                active.set(false)
                listener.onStatus("Realtime đã đóng: $code")
                cancelDrainTimeout()
                senderExecutor.shutdown()
                finishPlayerAfterQueuedAudio()
                timeoutExecutor.shutdownNow()
            }
        })
    }

    fun send(frame: AudioFrame) {
        if (!active.get() || !acceptingInput.get() || frame.samples.isEmpty()) return
        synchronized(inputLock) {
            if (!active.get() || !acceptingInput.get()) return
            if (frame.sampleRate != 16000) {
                listener.onError("Realtime yêu cầu PCM đầu vào 16 kHz; nhận ${frame.sampleRate} Hz.")
                return
            }
            frame.samples.forEach { pendingInput.add(it) }
            while (pendingInput.size >= inputSamplesPerChunk) {
                val source = takeInputChunk(inputSamplesPerChunk)
                if (!sendPcmChunk(source)) break
            }
        }
    }

    /** Flush the final partial frame with silence padding before asking the server to drain. */
    fun stop() {
        if (!active.get() || !acceptingInput.compareAndSet(true, false)) return
        synchronized(inputLock) {
            if (pendingInput.isNotEmpty()) {
                val padded = ShortArray(inputSamplesPerChunk)
                for (i in pendingInput.indices) padded[i] = pendingInput[i]
                pendingInput.clear()
                sendPcmChunk(padded)
            }
        }
        listener.onStatus("Đang đóng phiên realtime; đang nhận phần dịch còn lại.")
        // Arm the timeout before sending close so a very fast session.closed cannot race shutdown.
        drainTimeout = timeoutExecutor.schedule({
            if (active.compareAndSet(true, false)) {
                listener.onStatus("Hết thời gian chờ drain; đóng kết nối an toàn.")
                socket?.close(1000, "client drain timeout")
                finishPlayerAfterQueuedAudio()
            }
            timeoutExecutor.shutdown()
        }, 15, TimeUnit.SECONDS)
        try {
            senderExecutor.execute {
                socket?.send(JSONObject().put("type", "session.close").toString())
            }
        } catch (_: RejectedExecutionException) {
            listener.onError("Hàng đợi gửi audio quá tải; không thể đóng phiên theo thứ tự an toàn.")
            active.set(false)
            socket?.close(1011, "outbound queue overloaded")
            senderExecutor.shutdownNow()
            finishPlayerAfterQueuedAudio()
        }
    }

    private fun takeInputChunk(count: Int): ShortArray {
        val chunk = ShortArray(count)
        for (i in 0 until count) chunk[i] = pendingInput[i]
        pendingInput.subList(0, count).clear()
        return chunk
    }

    private fun sendPcmChunk(source: ShortArray): Boolean {
        val pcm24k = resample16kTo24k(source)
        val encoded = Base64.encodeToString(shortsToBytes(pcm24k), Base64.NO_WRAP)
        val event = JSONObject()
            .put("type", "session.input_audio_buffer.append")
            .put("audio", encoded)
        return try {
            senderExecutor.execute {
                if (active.get()) {
                    val sent = socket?.send(event.toString()) ?: false
                    if (!sent) {
                        listener.onError("WebSocket từ chối audio frame; kết nối có thể đã đóng.")
                        active.set(false)
                        socket?.cancel()
                    }
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            listener.onError("Mạng xử lý chậm: hàng đợi audio đạt giới hạn 25 frame (khoảng 5 giây). Đã dừng gửi để tránh trễ dịch kéo dài.")
            active.set(false)
            socket?.close(1013, "audio backpressure")
            senderExecutor.shutdownNow()
            false
        }
    }

    private fun handleEvent(raw: String) {
        try {
            val event = JSONObject(raw)
            when (event.optString("type")) {
                "session.created" -> listener.onStatus("Realtime session đã tạo.")
                "session.updated" -> listener.onStatus("Realtime sẵn sàng dịch.")
                "session.input_transcript.delta" -> listener.onSourceText(event.optString("delta"))
                "session.output_transcript.delta" -> listener.onTranslatedText(event.optString("delta"), false)
                "session.output_transcript.done" -> listener.onTranslatedText(event.optString("transcript"), true)
                "session.output_audio.delta" -> {
                    if (playTranslatedAudio) {
                        val bytes = Base64.decode(event.optString("delta"), Base64.DEFAULT)
                        // Single-thread executor preserves audio delta order and drains before release.
                        playerExecutor.execute { writeAudio(bytes) }
                    }
                }
                "session.closed" -> {
                    active.set(false)
                    listener.onStatus("Phiên realtime đã đóng hoàn tất.")
                    socket?.close(1000, "session closed")
                    cancelDrainTimeout()
                    finishPlayerAfterQueuedAudio()
                    senderExecutor.shutdown()
                    timeoutExecutor.shutdownNow()
                }
                "error" -> listener.onError(
                    "Realtime API: ${event.optJSONObject("error")?.optString("message") ?: "unknown error"}"
                )
            }
        } catch (e: Exception) {
            listener.onError("Không đọc được realtime event: ${e.message}")
        }
    }

    private fun createPlayer() {
        val min = AudioTrack.getMinBufferSize(
            24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (min <= 0) {
            listener.onError("Thiết bị không hỗ trợ AudioTrack PCM 24 kHz.")
            return
        }
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(24000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(min * 4, 48_000))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.play()
            audioTrack = track
        } catch (e: Exception) {
            listener.onError("Không khởi tạo được AudioTrack: ${e.message}")
        }
    }

    private fun writeAudio(bytes: ByteArray) {
        val track = audioTrack ?: return
        if (bytes.isEmpty()) return
        var offset = 0
        // Do not gate on active: session.closed is sent after final audio deltas, which must drain.
        while (offset < bytes.size) {
            val written = try { track.write(bytes, offset, bytes.size - offset) }
            catch (_: IllegalStateException) { AudioTrack.ERROR_INVALID_OPERATION }
            if (written <= 0) {
                listener.onError("AudioTrack write lỗi: $written")
                break
            }
            offset += written
        }
    }

    private fun cancelDrainTimeout() {
        drainTimeout?.cancel(false)
        drainTimeout = null
    }

    private fun finishPlayerAfterQueuedAudio() {
        if (!cleanupStarted.compareAndSet(false, true)) return
        try {
            playerExecutor.execute {
                releasePlayer()
                playerExecutor.shutdown()
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            releasePlayer()
        }
    }

    @Synchronized
    private fun releasePlayer() {
        val track = audioTrack ?: return
        audioTrack = null
        try { track.pause() } catch (_: Exception) {}
        try { track.flush() } catch (_: Exception) {}
        try { track.release() } catch (_: Exception) {}
    }

    private fun resample16kTo24k(input: ShortArray): ShortArray {
        val output = ShortArray(input.size * 3 / 2)
        for (i in output.indices) {
            val sourcePosition = i * 2.0 / 3.0
            val left = sourcePosition.toInt().coerceAtMost(input.lastIndex)
            val right = (left + 1).coerceAtMost(input.lastIndex)
            val fraction = sourcePosition - left
            val value = input[left] * (1.0 - fraction) + input[right] * fraction
            output[i] = value.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return output
    }

    private fun shortsToBytes(samples: ShortArray): ByteArray {
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buffer.putShort(it) }
        return buffer.array()
    }
}
