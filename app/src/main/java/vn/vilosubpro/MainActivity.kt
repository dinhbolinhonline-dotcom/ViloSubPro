package vn.vilosubpro

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import vn.vilosubpro.ai.*
import vn.vilosubpro.ai.cloud.*
import vn.vilosubpro.integration.*
import vn.vilosubpro.speech.*
import vn.vilosubpro.overlay.SubtitleOverlayService

class MainActivity : AppCompatActivity(), PipelineListener {
    private lateinit var webView: WebView
    private lateinit var localPlayer: LocalVideoPlayer
    private lateinit var address: EditText
    private lateinit var status: TextView
    private lateinit var transcriptView: TextView
    private lateinit var translationView: TextView
    private lateinit var targetSpinner: Spinner
    private lateinit var speakCheck: CheckBox
    private lateinit var overlayCheck: CheckBox
    private lateinit var realtimeCheck: CheckBox

    private val languages = listOf(
        "Tiếng Việt", "English", "Español", "Português", "Français",
        "日本語", "Русский", "中文", "Deutsch", "한국어",
        "हिन्दी", "Bahasa Indonesia", "Italiano"
    )
    private val projectionRequest = 4102
    private val micRequest = 4103
    private val overlayRequest = 4104
    private val localVideoRequest = 4105
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val settingsStore by lazy { SettingsStore(this) }
    private lateinit var speechQueue: SpeechQueue
    private lateinit var presenter: SubtitlePresenter
    private var pipeline: RealtimeTranslationPipeline? = null
    private var realtimeClient: RealtimeTranslationClient? = null
    private val realtimeCaptionBuffer = StringBuilder()
    private var pcmListener: CapturePcmBus.Listener? = null
    private var cloudConfig: CloudBackendConfig? = null
    private var captureFlowInProgress = false
    private var captureActive = false
    private val captureStateListener = CapturePcmBus.StateListener {
        runOnUiThread {
            captureActive = false
            finishAudioPipelineStop()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speechQueue = SpeechQueue(this) { message -> runOnUiThread { status.text = message } }
        presenter = SubtitlePresenter(this, speechQueue)
        buildInterface()
        CapturePcmBus.subscribeState(captureStateListener)
    }

    private fun buildInterface() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 12, 16, 8)
            setBackgroundColor(0xFF11131A.toInt())
        }
        page.addView(TextView(this).apply {
            text = "ViloSub Pro"
            textSize = 25f
            setTextColor(0xFFFFFFFF.toInt())
        })
        page.addView(TextView(this).apply {
            text = "HYBRID AI · REALTIME TRANSLATION · P13"
            textSize = 10f
            setTextColor(0xFFB9B4C8.toInt())
        })

        val addressRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        address = EditText(this).apply {
            hint = "Dán link video / website"
            setSingleLine(true)
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF9B9AA4.toInt())
            setBackgroundColor(0xFF252833.toInt())
        }
        val open = Button(this).apply { text = "Mở"; isAllCaps = false }
        addressRow.addView(address, LinearLayout.LayoutParams(0, 52, 1f))
        addressRow.addView(open, LinearLayout.LayoutParams(-2, 52))
        page.addView(addressRow)
        open.setOnClickListener { openAddress() }

        val settingsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        targetSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, languages)
            setSelection(0)
        }
        speakCheck = CheckBox(this).apply { text = "Đọc"; isChecked = true; setTextColor(0xFFFFFFFF.toInt()) }
        overlayCheck = CheckBox(this).apply { text = "Phụ đề nổi"; setTextColor(0xFFFFFFFF.toInt()) }
        realtimeCheck = CheckBox(this).apply {
            text = "Realtime"
            isChecked = true
            setTextColor(0xFFFFFFFF.toInt())
        }
        settingsRow.addView(targetSpinner, LinearLayout.LayoutParams(0, 52, 1f))
        settingsRow.addView(speakCheck)
        settingsRow.addView(overlayCheck)
        page.addView(realtimeCheck)
        page.addView(settingsRow)

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val configButton = Button(this).apply { text = "Cloud"; isAllCaps = false }
        val startButton = Button(this).apply { text = "Bắt đầu"; isAllCaps = false }
        val stopButton = Button(this).apply { text = "Dừng"; isAllCaps = false }
        buttons.addView(configButton, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(startButton, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(stopButton, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(buttons)
        configButton.setOnClickListener { showCloudConfigDialog() }
        startButton.setOnClickListener { requestCapturePermission() }
        stopButton.setOnClickListener { stopAll() }

        status = TextView(this).apply {
            text = "P13: cần cấu hình backend STT + Translation trước khi dịch thực tế."
            textSize = 12f
            setTextColor(0xFFFFD79A.toInt())
            setPadding(0, 5, 0, 5)
        }
        page.addView(status)

        transcriptView = TextView(this).apply {
            text = "Lời thoại gốc sẽ hiển thị tại đây."
            textSize = 13f
            setTextColor(0xFFE1E1E8.toInt())
            setPadding(8, 8, 8, 8)
        }
        translationView = TextView(this).apply {
            text = "Bản dịch sẽ hiển thị tại đây."
            textSize = 16f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(8, 8, 8, 8)
        }
        page.addView(transcriptView)
        page.addView(translationView)

        localPlayer = LocalVideoPlayer(this).apply { visibility = android.view.View.GONE }
        page.addView(localPlayer, LinearLayout.LayoutParams(-1, 220))

        val browserControls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val backButton = Button(this).apply { text = "‹"; isAllCaps = false }
        val forwardButton = Button(this).apply { text = "›"; isAllCaps = false }
        val reloadButton = Button(this).apply { text = "↻"; isAllCaps = false }
        val localVideoButton = Button(this).apply { text = "Video"; isAllCaps = false }
        browserControls.addView(backButton, LinearLayout.LayoutParams(0, -2, 1f))
        browserControls.addView(forwardButton, LinearLayout.LayoutParams(0, -2, 1f))
        browserControls.addView(reloadButton, LinearLayout.LayoutParams(0, -2, 1f))
        browserControls.addView(localVideoButton, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(browserControls)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            setBackgroundColor(0xFF000000.toInt())
        }
        page.addView(webView, LinearLayout.LayoutParams(-1, 0, 1f))
        backButton.setOnClickListener { if (webView.canGoBack()) webView.goBack() }
        forwardButton.setOnClickListener { if (webView.canGoForward()) webView.goForward() }
        reloadButton.setOnClickListener { webView.reload() }
        localVideoButton.setOnClickListener { openLocalVideoPicker() }
        setContentView(page)

        val saved = settingsStore.read()
        val index = languages.indexOf(saved.targetLanguage).coerceAtLeast(0)
        targetSpinner.setSelection(index)
        speakCheck.isChecked = saved.speakTranslatedText
        overlayCheck.isChecked = saved.showFloatingSubtitle
    }

    private fun showCloudConfigDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 8, 20, 0)
        }
        val urlInput = EditText(this).apply {
            hint = "https://your-backend.example"
            setSingleLine(true)
            setText(cloudConfig?.baseUrl.orEmpty())
        }
        val tokenInput = EditText(this).apply {
            hint = "Bearer token (chỉ lưu trong phiên hiện tại)"
            setSingleLine(true)
            inputType = 0x81
        }
        box.addView(urlInput)
        box.addView(tokenInput)
        AlertDialogBuilder.show(
            activity = this,
            title = "Cấu hình Hybrid Cloud",
            message = "Âm thanh sẽ được gửi tới backend bạn cấu hình để STT và dịch. Chỉ tiếp tục nếu bạn tin cậy backend.",
            view = box,
            positive = "Lưu phiên",
            negative = "Hủy"
        ) {
            val url = urlInput.text.toString().trim()
            val token = tokenInput.text.toString().trim()
            try {
                val config = CloudBackendConfig(url, token)
                config.validate()
                cloudConfig = config
                status.text = "Đã lưu cấu hình Cloud trong bộ nhớ phiên. Chưa xác minh backend."
            } catch (e: Exception) {
                status.text = e.message ?: "Cấu hình không hợp lệ."
            }
        }
    }

    private fun requestCapturePermission() {
        if (captureActive || captureFlowInProgress) {
            status.text = "Phiên thu âm đang chạy hoặc đang chờ cấp quyền. Hãy dừng phiên hiện tại trước."
            return
        }
        if (cloudConfig == null) {
            status.text = "Chưa cấu hình backend STT/Translation. Nhấn Cloud để cấu hình."
            return
        }
        if (overlayCheck.isChecked && !Settings.canDrawOverlays(this)) {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivityForResult(intent, overlayRequest)
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), micRequest)
            return
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureFlowInProgress = true
        startActivityForResult(manager.createScreenCaptureIntent(), projectionRequest)
    }

    private fun startPipeline() {
        val config = cloudConfig ?: return
        realtimeClient?.stop()
        realtimeClient = null
        realtimeCaptionBuffer.clear()
        transcriptView.text = "Lời thoại gốc sẽ hiển thị tại đây."
        translationView.text = "Bản dịch sẽ hiển thị tại đây."
        if (realtimeCheck.isChecked) {
            pipeline?.stop()
            pipeline = null
            val target = targetLanguageCode(languages[targetSpinner.selectedItemPosition])
            val client = RealtimeTranslationClient(
                config = config,
                targetLanguage = target,
                playTranslatedAudio = speakCheck.isChecked,
                listener = object : RealtimeTranslationClient.Listener {
                    override fun onStatus(message: String) {
                        runOnUiThread { status.text = message }
                    }
                    override fun onTranslatedText(delta: String, complete: Boolean) {
                        runOnUiThread {
                            if (complete) {
                                if (delta.isNotBlank()) {
                                    realtimeCaptionBuffer.setLength(0)
                                    realtimeCaptionBuffer.append(delta)
                                }
                            } else {
                                realtimeCaptionBuffer.append(delta)
                            }
                            translationView.text = "$target: $realtimeCaptionBuffer"
                            if (complete && realtimeCaptionBuffer.isNotBlank()) {
                                presenter.present(
                                    realtimeCaptionBuffer.toString(),
                                    target,
                                    speak = false,
                                    showOverlay = overlayCheck.isChecked
                                )
                            }
                        }
                    }
                    override fun onSourceText(delta: String) {
                        runOnUiThread {
                            if (delta.isNotBlank()) transcriptView.append(delta)
                        }
                    }
                    override fun onError(message: String) {
                        runOnUiThread { status.text = "Realtime lỗi: $message" }
                    }
                }
            )
            realtimeClient = client
            pcmListener?.let { CapturePcmBus.unsubscribe(it) }
            val listener = CapturePcmBus.Listener { frame -> client.send(frame) }
            pcmListener = listener
            CapturePcmBus.subscribe(listener)
            client.connect()
            settingsStore.save(settingsStore.read().copy(
                targetLanguage = target,
                speakTranslatedText = speakCheck.isChecked,
                showFloatingSubtitle = overlayCheck.isChecked,
                cloudEnabled = true
            ))
            status.text = "Đang kết nối Realtime Translation qua backend bảo mật."
            return
        }

        val stt = HybridSpeechRouter(
            onDevice = null,
            cloud = ViloSubCloudSttProvider(config),
            mode = ProcessingMode.CLOUD_FIRST
        )
        val translation = HybridTranslationRouter(
            local = null,
            cloud = ViloSubCloudTranslationProvider(config),
            mode = ProcessingMode.CLOUD_FIRST
        )
        val target = targetLanguageCode(languages[targetSpinner.selectedItemPosition])
        val source = null // Auto-detect; user-selected source language can be added in a later settings screen.
        pipeline?.stop()
        pipeline = RealtimeTranslationPipeline(
            stt, translation,
            targetLanguage = { target },
            sourceLanguage = { source },
            listener = this
        )
        pcmListener?.let { CapturePcmBus.unsubscribe(it) }
        val listener = CapturePcmBus.Listener { frame -> pipeline?.submitAudioFrame(frame) }
        pcmListener = listener
        CapturePcmBus.subscribe(listener)
        pipeline?.start()
        val saved = settingsStore.read()
        settingsStore.save(saved.copy(
            targetLanguage = target,
            speakTranslatedText = speakCheck.isChecked,
            showFloatingSubtitle = overlayCheck.isChecked,
            cloudEnabled = true
        ))
        status.text = "Pipeline khởi động. Cloud backend sẽ nhận PCM theo từng đoạn khi có tiếng nói."
    }

    private fun targetLanguageCode(label: String): String = when (label) {
        "Tiếng Việt" -> "vi-VN"
        "English" -> "en-US"
        "中文" -> "zh-CN"
        "日本語" -> "ja-JP"
        "한국어" -> "ko-KR"
        "Bahasa Indonesia" -> "id-ID"
        "Français" -> "fr-FR"
        "Deutsch" -> "de-DE"
        "Español" -> "es-ES"
        "Português" -> "pt-PT"
        "Русский" -> "ru-RU"
        "हिन्दी" -> "hi-IN"
        "Italiano" -> "it-IT"
        else -> "vi-VN"
    }

    private fun openAddress() {
        var value = address.text.toString().trim()
        if (value.isBlank()) return
        if (!value.startsWith("https://") && !value.startsWith("http://")) {
            value = "https://www.google.com/search?q=" + Uri.encode(value)
        }
        val mediaPath = Uri.parse(value).lastPathSegment.orEmpty().lowercase()
        val directMedia = listOf(".mp4", ".m4v", ".webm", ".m3u8", ".mp3", ".m4a")
            .any { mediaPath.endsWith(it) }
        if (directMedia) {
            localPlayer.visibility = android.view.View.VISIBLE
            localPlayer.play(Uri.parse(value))
            status.text = "Đang phát media trực tiếp trong ViloSub."
        } else {
            localPlayer.visibility = android.view.View.GONE
            webView.loadUrl(value)
        }
    }

    private fun openLocalVideoPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, localVideoRequest)
    }

    private fun stopAll() {
        captureFlowInProgress = false
        if (captureActive && !isFinishing && !isDestroyed) {
            // Let the running Service drain its reader and notify us before the pipeline is stopped.
            startService(Intent(this, AudioCaptureService::class.java).setAction(AudioCaptureService.ACTION_STOP))
            status.text = "Đang dừng thu âm và chờ gửi nốt dữ liệu âm thanh cuối…"
        } else {
            // During Activity destruction, stopService invokes Service.onDestroy for cleanup;
            // the Activity cannot wait for the asynchronous reader drain at this point.
            stopService(Intent(this, AudioCaptureService::class.java))
            captureActive = false
            finishAudioPipelineStop()
        }
        speechQueue.clear()
        presenter.hideOverlay()
    }

    private fun finishAudioPipelineStop() {
        pipeline?.stop()
        pipeline = null
        realtimeClient?.stop()
        realtimeClient = null
        pcmListener?.let { CapturePcmBus.unsubscribe(it) }
        pcmListener = null
        if (!isDestroyed) status.text = "Đã dừng thu âm; đang hoàn tất phiên dịch cuối cùng nếu có."
    }

    override fun onStatus(message: String) { runOnUiThread { status.text = message } }
    override fun onTranscript(segment: TranscriptSegment) {
        runOnUiThread { transcriptView.text = "Gốc (${segment.sourceLanguage ?: "auto"}): ${segment.text}" }
    }
    override fun onTranslation(result: TranslationResult) {
        runOnUiThread {
            translationView.text = "${result.targetLanguage}: ${result.translatedText}"
            presenter.present(
                result.translatedText,
                result.targetLanguage,
                speakCheck.isChecked,
                overlayCheck.isChecked
            )
        }
    }
    override fun onError(message: String) { runOnUiThread { status.text = "Lỗi: $message" } }

    @Deprecated("Deprecated by Android; retained for compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            localVideoRequest -> {
                if (resultCode == Activity.RESULT_OK && data?.data != null) {
                    val uri = data.data!!
                    try {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: Exception) { }
                    localPlayer.visibility = android.view.View.VISIBLE
                    localPlayer.play(uri)
                    status.text = "Đang phát video cục bộ trong ViloSub."
                }
            }
            overlayRequest -> {
                if (Settings.canDrawOverlays(this)) requestCapturePermission()
                else status.text = "Bạn chưa cấp quyền phụ đề nổi."
            }
            projectionRequest -> {
                captureFlowInProgress = false
                if (resultCode == Activity.RESULT_OK && data != null) {
                    captureActive = true
                    val service = Intent(this, AudioCaptureService::class.java).apply {
                        action = AudioCaptureService.ACTION_START
                        putExtra(AudioCaptureService.EXTRA_RESULT_CODE, resultCode)
                        putExtra(AudioCaptureService.EXTRA_RESULT_DATA, data)
                    }
                    try {
                        ContextCompat.startForegroundService(this, service)
                        startPipeline()
                    } catch (e: Exception) {
                        captureActive = false
                        status.text = "Không thể khởi động dịch vụ thu âm: ${e.message ?: "lỗi hệ thống"}"
                    }
                } else status.text = "Bạn đã từ chối quyền thu âm hệ thống."
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == micRequest) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                requestCapturePermission()
            } else {
                status.text = "Cần quyền micro để sử dụng AudioPlaybackCapture."
            }
        }
    }

    override fun onBackPressed() {
        if (localPlayer.visibility == android.view.View.VISIBLE) {
            localPlayer.pause()
            localPlayer.visibility = android.view.View.GONE
        } else if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        stopAll()
        localPlayer.release()
        CapturePcmBus.unsubscribeState(captureStateListener)
        speechQueue.shutdown()
        uiScope.cancel()
        webView.destroy()
        super.onDestroy()
    }
}

/** Small helper to keep the P5 sample independent of Material AlertDialog dependencies. */
private object AlertDialogBuilder {
    fun show(
        activity: Activity,
        title: String,
        message: String,
        view: android.view.View,
        positive: String,
        negative: String,
        onPositive: () -> Unit
    ) {
        android.app.AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setView(view)
            .setPositiveButton(positive) { _, _ -> onPositive() }
            .setNegativeButton(negative, null)
            .show()
    }
}
