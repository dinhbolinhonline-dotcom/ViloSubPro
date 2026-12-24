package vn.vilosubpro.speech

import android.content.Context
import android.content.Intent
import vn.vilosubpro.overlay.SubtitleOverlayService

/**
 * Sends translated text to the optional overlay and TTS queue.
 * Caller must obtain overlay permission before enabling overlay.
 */
class SubtitlePresenter(
    private val context: Context,
    private val speechQueue: SpeechQueue
) {
    fun present(translatedText: String, targetLanguageTag: String, speak: Boolean, showOverlay: Boolean) {
        val text = translatedText.trim()
        if (text.isEmpty()) return

        if (showOverlay) {
            val intent = Intent(context, SubtitleOverlayService::class.java).apply {
                action = SubtitleOverlayService.ACTION_SHOW
                putExtra(SubtitleOverlayService.EXTRA_TEXT, text)
            }
            context.startService(intent)
        }
        if (speak) speechQueue.enqueue(text, targetLanguageTag)
    }

    fun hideOverlay() {
        context.startService(
            Intent(context, SubtitleOverlayService::class.java)
                .setAction(SubtitleOverlayService.ACTION_HIDE)
        )
    }
}
