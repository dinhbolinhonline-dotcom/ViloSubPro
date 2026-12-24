package vn.vilosubpro.ai

interface SpeechToTextProvider {
    val id: String
    suspend fun transcribe(frames: List<AudioFrame>, preferredSourceLanguage: String?): TranscriptSegment
}

interface TranslationProvider {
    val id: String
    fun supports(sourceLanguage: String?, targetLanguage: String): Boolean
    suspend fun translate(text: String, sourceLanguage: String?, targetLanguage: String): String
}

interface TextToSpeechProvider {
    val id: String
    fun speak(output: SpeechOutput)
    fun stop()
}

class ProviderUnavailableException(message: String) : Exception(message)
