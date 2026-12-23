package org.animatinee.checks

import com.fasterxml.jackson.databind.ObjectMapper
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class LiveFrameHostCheck {
    // Keep this list aligned with the provider's registered frame hosts. The
    // shared health tests compile against every provider, including minimal
    // release-smoke fixtures that do not include the AniWave module.
    private val registeredHosts = listOf(
        "strm.cx" to "strm.cx",
        "megaplay.buzz" to "MegaPlay",
        "megaplays.se" to "MegaPlay",
        "vidwish.live" to "MegaPlay",
        "vidtube.site" to "MegaPlay",
        "vidcloud.co" to "VidCloud",
        "vidcloud.stream" to "VidCloud",
        "vidcloud.pro" to "VidCloud",
        "videostr.net" to "VidCloud",
    )

    @Test(timeout = 300_000)
    fun everyRegisteredFrameHostIsReachable() {
        val output = System.getenv("ANIMATINEE_HEALTH_DIR")
        assumeTrue("Live checks run in the nightly workflow", !output.isNullOrBlank())
        assumeTrue("Frame host checks run with the AniWave module", System.getenv("MODULE") == "AniWave")
        val results = registeredHosts.map { (host, label) ->
            val result = try {
                runBlocking { withTimeout(12_000L) { probe(host) } }
            } catch (_: TimeoutCancellationException) {
                mapOf("host" to host, "label" to label, "passed" to false, "failure" to "TimeoutCancellationException")
            } catch (error: Exception) {
                mapOf("host" to host, "label" to label, "passed" to false, "failure" to error.javaClass.simpleName)
            }
            result
        }
        val directory = File(checkNotNull(output)).apply { mkdirs() }
        ObjectMapper().writeValue(File(directory, "frame-hosts.json"), results)
        assertTrue("One or more frame hosts failed; see the frame host report", results.all { it["passed"] == true })
    }

    private fun probe(host: String): Map<String, Any> {
        val connection = URL("https://$host/").openConnection() as HttpURLConnection
        connection.connectTimeout = 12_000
        connection.readTimeout = 12_000
        connection.instanceFollowRedirects = false
        return try {
            val status = connection.responseCode
            mapOf("host" to host, "status" to status, "passed" to (status in 200..499))
        } finally {
            connection.disconnect()
        }
    }
}
