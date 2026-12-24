package vn.vilosubpro.speech

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sequential Android TTS queue. Prevents overlapping translated utterances.
 * This is device TTS, not a cloud neural voice provider.
 */
class SpeechQueue(
    context: Context,
    private val onStatus: (String) -> Unit = {}
) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private val queue = ConcurrentLinkedQueue<SpeechItem>()
    private val ready = AtomicBoolean(false)
    private val speaking = AtomicBoolean(false)

    data class SpeechItem(
        val text: String,
        val languageTag: String,
        val rate: Float = 1.0f
    )

    init {
        tts = TextToSpeech(appContext, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ready.set(true)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    speaking.set(true)
                }
                override fun onDone(utteranceId: String?) {
                    speaking.set(false)
                    playNext()
                }
                @Deprecated("Deprecated by Android")
                override fun onError(utteranceId: String?) {
                    speaking.set(false)
                    onStatus("TTS gặp lỗi khi đọc câu.")
                    playNext()
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    speaking.set(false)
                    onStatus("TTS lỗi mã $errorCode.")
                    playNext()
                }
            })
            onStatus("TTS đã sẵn sàng.")
            playNext()
        } else {
            onStatus("Không khởi tạo được Android Text-to-Speech.")
        }
    }

    @Synchronized
    fun enqueue(text: String, languageTag: String, rate: Float = 1.0f) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        // Drop exact consecutive duplicates to avoid repeated subtitle/TTS events.
        val tail = queue.peek()
        if (tail?.text == clean && tail.languageTag == languageTag) return
        queue.offer(SpeechItem(clean, languageTag, rate.coerceIn(0.75f, 1.35f)))
        playNext()
    }

    @Synchronized
    private fun playNext() {
        if (!ready.get() || speaking.get()) return
        val item = queue.poll() ?: return
        val locale = localeFor(item.languageTag)
        val engine = tts ?: return
        val languageResult = engine.setLanguage(locale)
        if (languageResult == TextToSpeech.LANG_MISSING_DATA ||
            languageResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            onStatus("Thiết bị chưa có dữ liệu TTS cho ${item.languageTag}.")
            playNext()
            return
        }
        engine.setSpeechRate(item.rate)
        val utteranceId = "vilosub-${System.nanoTime()}"
        val result = engine.speak(item.text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result == TextToSpeech.ERROR) {
            onStatus("Không đưa được câu vào hàng đợi TTS.")
            playNext()
        } else {
            speaking.set(true)
        }
    }

    @Synchronized
    fun clear() {
        queue.clear()
        tts?.stop()
        speaking.set(false)
    }

    fun shutdown() {
        clear()
        ready.set(false)
        tts?.shutdown()
        tts = null
    }

    private fun localeFor(tag: String): Locale {
        val normalized = tag.trim()
        return when (normalized.lowercase(Locale.ROOT)) {
            "tiếng việt", "vietnamese" -> Locale.forLanguageTag("vi-VN")
            "english" -> Locale.forLanguageTag("en-US")
            "中文（简体）", "chinese simplified" -> Locale.forLanguageTag("zh-CN")
            "中文（繁體）", "chinese traditional" -> Locale.forLanguageTag("zh-TW")
            "日本語", "japanese" -> Locale.JAPANESE
            "한국어", "korean" -> Locale.KOREAN
            "ไทย", "thai" -> Locale.forLanguageTag("th-TH")
            "bahasa indonesia", "indonesian" -> Locale.forLanguageTag("id-ID")
            "français", "french" -> Locale.FRENCH
            "deutsch", "german" -> Locale.GERMAN
            "español", "spanish" -> Locale("es")
            "português", "portuguese" -> Locale("pt")
            "русский", "russian" -> Locale("ru")
            "हिन्दी", "hindi" -> Locale("hi")
            "العربية", "arabic" -> Locale("ar")
            else -> Locale.forLanguageTag(normalized)
        }
    }
}
