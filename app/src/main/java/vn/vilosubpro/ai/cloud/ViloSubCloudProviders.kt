package vn.vilosubpro.ai.cloud

import org.json.JSONObject
import vn.vilosubpro.ai.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

data class CloudBackendConfig(
    val baseUrl: String,
    val bearerToken: String
) {
    fun validate() {
        require(baseUrl.startsWith("https://")) { "Backend URL phải dùng HTTPS." }
        require(bearerToken.isNotBlank()) { "Thiếu bearer token." }
    }
}

/**
 * Vendor-neutral adapter for the ViloSub backend contract:
 * POST /v1/stt/transcribe multipart field "file" (16 kHz mono PCM WAV),
 * response JSON: {"text":"...", "language":"en", "start_ms":0, "end_ms":1200}
 * POST /v1/translation/translate JSON:
 * {"text":"...", "source_language":"en", "target_language":"vi"}
 * response JSON: {"translated_text":"..."}
 *
 * The backend must implement authentication, provider routing, quotas, logging controls,
 * data-retention policy and actual STT/translation vendors. Never embed a provider secret here.
 */
class ViloSubCloudSttProvider(
    private val config: CloudBackendConfig
) : SpeechToTextProvider {
    override val id: String = "vilosub-cloud-stt"

    override suspend fun transcribe(
        frames: List<AudioFrame>,
        preferredSourceLanguage: String?
    ): TranscriptSegment {
        config.validate()
        val samples = frames.flatMap { it.samples.asIterable() }.toShortArray()
        require(samples.isNotEmpty()) { "Không có PCM audio." }
        val wav = pcmToWav(samples, frames.first().sampleRate)
        val boundary = "----ViloSub${UUID.randomUUID().toString().replace("-", "")}"
        val body = ByteArrayOutputStream()
        val out = DataOutputStream(body)
        fun field(name: String, value: String) {
            out.writeBytes("--$boundary\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"$name\"\r\n\r\n")
            out.write(value.toByteArray(Charsets.UTF_8))
            out.writeBytes("\r\n")
        }
        field("source_language", preferredSourceLanguage ?: "auto")
        out.writeBytes("--$boundary\r\n")
        out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n")
        out.writeBytes("Content-Type: audio/wav\r\n\r\n")
        out.write(wav)
        out.writeBytes("\r\n--$boundary--\r\n")
        out.flush()

        val response = request(
            "/v1/stt/transcribe",
            "multipart/form-data; boundary=$boundary",
            body.toByteArray()
        )
        val json = JSONObject(response)
        val text = json.optString("text").trim()
        if (text.isEmpty()) throw ProviderUnavailableException("STT backend trả về transcript rỗng.")
        return TranscriptSegment(
            id = -1L,
            text = text,
            sourceLanguage = json.optString("language").takeIf { it.isNotBlank() && it != "null" },
            startMs = json.optLong("start_ms", 0L),
            endMs = json.optLong("end_ms", 0L),
            isFinal = true
        )
    }

    private fun pcmToWav(samples: ShortArray, sampleRate: Int): ByteArray {
        val dataSize = samples.size * 2
        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray())
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray())
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(1)
        buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * 2)
        buffer.putShort(2)
        buffer.putShort(16)
        buffer.put("data".toByteArray())
        buffer.putInt(dataSize)
        samples.forEach { buffer.putShort(it) }
        return buffer.array()
    }

    private fun request(path: String, contentType: String, payload: ByteArray): String {
        val url = URL(config.baseUrl.trimEnd('/') + path)
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 30_000
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${config.bearerToken}")
            setRequestProperty("Content-Type", contentType)
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.use { it.write(payload) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw ProviderUnavailableException("Backend HTTP $code: ${text.take(300)}")
            return text
        } finally {
            connection.disconnect()
        }
    }
}

class ViloSubCloudTranslationProvider(
    private val config: CloudBackendConfig
) : TranslationProvider {
    override val id: String = "vilosub-cloud-translation"

    override fun supports(sourceLanguage: String?, targetLanguage: String): Boolean =
        targetLanguage.isNotBlank() && targetLanguage != "Auto detect"

    override suspend fun translate(text: String, sourceLanguage: String?, targetLanguage: String): String {
        config.validate()
        val payload = JSONObject().apply {
            put("text", text)
            put("source_language", sourceLanguage ?: "auto")
            put("target_language", targetLanguage)
        }.toString().toByteArray(Charsets.UTF_8)
        val response = postJson("/v1/translation/translate", payload)
        return JSONObject(response).optString("translated_text").trim().also {
            if (it.isEmpty()) throw ProviderUnavailableException("Translation backend trả về kết quả rỗng.")
        }
    }

    private fun postJson(path: String, payload: ByteArray): String {
        val connection = (URL(config.baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 30_000
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${config.bearerToken}")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.use { it.write(payload) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw ProviderUnavailableException("Backend HTTP $code: ${text.take(300)}")
            return text
        } finally { connection.disconnect() }
    }
}
