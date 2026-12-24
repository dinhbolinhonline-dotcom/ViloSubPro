package vn.vilosubpro.ai

/**
 * Explicit placeholders: these fail clearly until a real engine is configured.
 * Never report successful transcription/translation from a no-op provider.
 */
class NotConfiguredSttProvider(override val id: String = "stt-not-configured") : SpeechToTextProvider {
    override suspend fun transcribe(
        frames: List<AudioFrame>,
        preferredSourceLanguage: String?
    ): TranscriptSegment {
        throw ProviderUnavailableException(
            "Chưa cài STT engine. Cần tích hợp mô hình on-device hoặc dịch vụ Cloud STT."
        )
    }
}

class NotConfiguredTranslationProvider(
    override val id: String = "translation-not-configured"
) : TranslationProvider {
    override fun supports(sourceLanguage: String?, targetLanguage: String) = false
    override suspend fun translate(text: String, sourceLanguage: String?, targetLanguage: String): String {
        throw ProviderUnavailableException("Translation provider chưa được cấu hình.")
    }
}
