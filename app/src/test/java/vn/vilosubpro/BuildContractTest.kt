package vn.vilosubpro

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BuildContractTest {

    @Test
    fun manifestDeclaresPlaybackCaptureForegroundService() {
        val manifest = File("src/main/AndroidManifest.xml").readText()

        assertTrue(manifest.contains("FOREGROUND_SERVICE_MEDIA_PROJECTION"))
        assertTrue(
            manifest.contains("foregroundServiceType=\"mediaProjection\"")
        )
    }

    @Test
    fun captureShutdownWaitsForReaderAndNotifiesAfterDrain() {
        val service = File("src/main/java/vn/vilosubpro/AudioCaptureService.kt").readText()
        val bus = File("src/main/java/vn/vilosubpro/integration/CapturePcmBus.kt").readText()

        assertTrue(service.contains("oldThread.join()"))

        val joinCall = service.indexOf("oldThread.join()")
        val releaseCallAfterJoin = service.indexOf("releaseResources()", joinCall)

        assertTrue(joinCall >= 0)
        assertTrue(releaseCallAfterJoin > joinCall)
        assertTrue(service.contains("CapturePcmBus.notifyCaptureStopped()"))
        assertTrue(bus.contains("fun notifyCaptureStopped()"))
    }

    @Test
    fun releaseDoesNotEmbedProviderKeys() {
        val sourceFiles = File("src/main").walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }
            .toList()

        val allSource = sourceFiles.joinToString("\n") { it.readText() }

        assertTrue(!allSource.contains("sk-proj-"))
        assertTrue(!allSource.contains("OPENAI_API_KEY="))
    }
}
