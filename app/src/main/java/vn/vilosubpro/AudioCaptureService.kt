package vn.vilosubpro

import vn.vilosubpro.ai.AudioFrame
import vn.vilosubpro.integration.CapturePcmBus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.pm.ServiceInfo
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicBoolean

class AudioCaptureService : Service() {
    companion object {
        const val ACTION_START = "vn.vilosubpro.action.START_CAPTURE"
        const val ACTION_STOP = "vn.vilosubpro.action.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "vilosub_capture"
        private const val NOTIFICATION_ID = 7101
        private const val TAG = "ViloSubCapture"
    }

    private var projection: MediaProjection? = null
    private var recorder: AudioRecord? = null
    private var captureThread: Thread? = null
    private val running = AtomicBoolean(false)
    // Ensures MediaProjection callback, UI stop, read-loop exit and onDestroy share one cleanup path.
    private val cleanupStarted = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopCapture()
            ACTION_START -> startCapture(intent, startId)
        }
        return START_NOT_STICKY
    }

    private fun startCapture(intent: Intent, startId: Int) {
        if (running.get()) return
        // A stop may still be waiting for the previous AudioRecord reader to exit.
        // Do not replace its resources with a new session in the same Service instance.
        if (cleanupStarted.get()) {
            Log.w(TAG, "Ignoring start while previous capture cleanup is in progress")
            stopSelf(startId)
            return
        }
        createNotificationChannel()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                buildNotification("Đang khởi tạo quyền thu âm…"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, buildNotification("Đang khởi tạo quyền thu âm…"))
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultData == null || resultCode == 0) {
            stopSelf()
            return
        }

        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, resultData)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopCapture()
                }
            }, android.os.Handler(mainLooper))

            val sampleRate = 16000
            val channelMask = AudioFormat.CHANNEL_IN_MONO
            val encoding = AudioFormat.ENCODING_PCM_16BIT
            val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelMask, encoding)
            if (minBuffer <= 0) throw IllegalStateException("AudioRecord buffer không hợp lệ: $minBuffer")

            val config = android.media.AudioPlaybackCaptureConfiguration.Builder(projection!!)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(encoding)
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .build()

            recorder = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuffer * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build()

            if (recorder?.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("AudioRecord không khởi tạo được")
            }

            recorder?.startRecording()
            running.set(true)
            updateNotification("Đang thu âm playback được ứng dụng nguồn cho phép · 16 kHz")
            captureThread = Thread({ readPcmLoop(minBuffer) }, "ViloSub-PcmCapture").apply { start() }
        } catch (e: Exception) {
            Log.e(TAG, "Không thể bắt đầu playback capture", e)
            updateNotification("Không thể thu âm: ${e.message ?: "lỗi không xác định"}")
            stopCapture()
        }
    }

    private fun readPcmLoop(bufferSize: Int) {
        val buffer = ShortArray((bufferSize / 2).coerceAtLeast(1024))
        try {
            while (running.get()) {
                val count = recorder?.read(buffer, 0, buffer.size) ?: break
                if (count > 0) {
                    val chunk = buffer.copyOf(count)
                    CapturePcmBus.publish(AudioFrame(chunk, 16000, System.currentTimeMillis()))
                    // PCM is passed in-process to the bounded pipeline; no audio file is written.
                } else if (count < 0) {
                    Log.w(TAG, "AudioRecord read returned $count")
                    break
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "PCM read loop failed", e)
        } finally {
            stopCapture()
        }
    }

    /**
     * Idempotent shutdown shared by explicit stop, projection revocation and read-loop exit.
     * AudioRecord is released only after the reader thread has fully exited. The potentially
     * unbounded join runs on a dedicated cleanup thread, never on the main thread.
     */
    private fun stopCapture() {
        if (!cleanupStarted.compareAndSet(false, true)) return

        running.set(false)
        val oldRecorder = recorder
        val oldProjection = projection
        val oldThread = captureThread
        recorder = null
        projection = null
        captureThread = null

        // stop() is the signal that unblocks AudioRecord.read().
        try { oldRecorder?.stop() } catch (_: Exception) {}

        val releaseResources = {
            try { oldRecorder?.release() } catch (_: Exception) {}
            try { oldProjection?.stop() } catch (_: Exception) {}
            CapturePcmBus.notifyCaptureStopped()
            android.os.Handler(mainLooper).post {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }

        if (oldThread != null && oldThread !== Thread.currentThread()) {
            Thread({
                try {
                    // AudioRecord.stop() should unblock read(); wait until it actually does.
                    oldThread.join()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    Log.w(TAG, "Cleanup thread interrupted while waiting for PCM reader")
                } finally {
                    releaseResources()
                }
            }, "ViloSub-CaptureCleanup").apply {
                isDaemon = true
                start()
            }
        } else {
            // Called by the reader's own finally block, after its last read/publish operation.
            releaseResources()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "ViloSub audio capture", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("ViloSub Pro")
            .setContentText(message)
            .setOngoing(true)
            .build()

    private fun updateNotification(message: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(message))
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }
}
