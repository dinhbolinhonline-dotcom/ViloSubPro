package vn.vilosubpro.ai

/**
 * Selection policy for PCM STT adapters. A real offline engine (e.g. Vosk/Sherpa-ONNX)
 * must be supplied by the app together with its model files.
 */
class HybridSpeechRouter(
    private val onDevice: SpeechToTextProvider?,
    private val cloud: SpeechToTextProvider?,
    private val mode: ProcessingMode
) {
    suspend fun transcribe(frames: List<AudioFrame>, sourceLanguage: String?): TranscriptSegment {
        val candidates = when (mode) {
            ProcessingMode.ON_DEVICE_FIRST -> listOfNotNull(onDevice, cloud)
            ProcessingMode.CLOUD_FIRST -> listOfNotNull(cloud, onDevice)
            ProcessingMode.OFFLINE_ONLY -> listOfNotNull(onDevice)
        }
        var error: Exception? = null
        for (provider in candidates) {
            try {
                return provider.transcribe(frames, sourceLanguage)
            } catch (e: Exception) {
                error = e
                if (mode == ProcessingMode.OFFLINE_ONLY) break
            }
        }
        throw ProviderUnavailableException(error?.message ?: "Chưa cấu hình STT provider")
    }
}
