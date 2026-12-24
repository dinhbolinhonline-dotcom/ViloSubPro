package vn.vilosubpro.ai

data class AudioFrame(
    val samples: ShortArray,
    val sampleRate: Int,
    val capturedAtMs: Long
)

data class TranscriptSegment(
    val id: Long,
    val text: String,
    val sourceLanguage: String?,
    val startMs: Long,
    val endMs: Long,
    val isFinal: Boolean
)

data class TranslationResult(
    val segmentId: Long,
    val sourceText: String,
    val translatedText: String,
    val sourceLanguage: String?,
    val targetLanguage: String,
    val provider: String
)

data class SpeechOutput(
    val text: String,
    val languageTag: String,
    val rate: Float = 1.0f
)

enum class ProcessingMode { ON_DEVICE_FIRST, CLOUD_FIRST, OFFLINE_ONLY }
