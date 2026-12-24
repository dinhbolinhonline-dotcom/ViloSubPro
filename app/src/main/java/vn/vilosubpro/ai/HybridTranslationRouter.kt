package vn.vilosubpro.ai

/**
 * Routes a translation request without silently pretending that a missing provider succeeded.
 * Providers are injected by the application; no vendor credentials are bundled in the APK.
 */
class HybridTranslationRouter(
    private val local: TranslationProvider?,
    private val cloud: TranslationProvider?,
    private val mode: ProcessingMode
) {
    suspend fun translate(
        text: String,
        sourceLanguage: String?,
        targetLanguage: String
    ): TranslationResult {
        val candidates = when (mode) {
            ProcessingMode.ON_DEVICE_FIRST -> listOfNotNull(local, cloud)
            ProcessingMode.CLOUD_FIRST -> listOfNotNull(cloud, local)
            ProcessingMode.OFFLINE_ONLY -> listOfNotNull(local)
        }

        var lastError: Exception? = null
        for (provider in candidates) {
            if (!provider.supports(sourceLanguage, targetLanguage)) continue
            try {
                val translated = provider.translate(text, sourceLanguage, targetLanguage)
                if (translated.isBlank()) throw ProviderUnavailableException("Provider returned empty translation")
                return TranslationResult(
                    segmentId = -1L,
                    sourceText = text,
                    translatedText = translated,
                    sourceLanguage = sourceLanguage,
                    targetLanguage = targetLanguage,
                    provider = provider.id
                )
            } catch (e: Exception) {
                lastError = e
                if (mode == ProcessingMode.OFFLINE_ONLY) break
            }
        }
        throw ProviderUnavailableException(
            lastError?.message ?: "Chưa cấu hình nhà cung cấp dịch phù hợp cho cặp ngôn ngữ này"
        )
    }
}
