package org.animatinee.checks

import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class LiveHomePageCheck {
    @Test(timeout = 300_000)
    fun firstHomePageHasTitles() {
        val output = System.getenv("ANIMATINEE_HEALTH_DIR")
        assumeTrue("Live checks run in the nightly workflow", !output.isNullOrBlank())
        val providers = ProviderDiscovery.fromPackage()
        check(providers.isNotEmpty()) { "The plugin registered no providers" }
        val results = providers.map { provider ->
            val failure = try {
                runBlocking { withTimeout(45_000L) { checkHomePage(provider) } }
            } catch (_: TimeoutCancellationException) {
                "Timed out waiting for the first home page"
            } catch (error: Exception) {
                // Source errors can contain signed URLs, cookies, or full response bodies.
                "getMainPage raised ${error.javaClass.simpleName}"
            }
            mapOf("provider" to provider.name, "failure" to failure)
        }
        check(results.map { it["provider"] }.distinct().size == results.size) {
            "Registered providers must have distinct names"
        }

        val directory = File(checkNotNull(output)).apply { mkdirs() }
        ObjectMapper().writeValue(File(directory, "report.json"), results)
        assertTrue("One or more home pages failed; see the health report", results.all { it["failure"] == null })
    }

    private suspend fun checkHomePage(provider: MainAPI): String? {
        if (!provider.hasMainPage) return "Provider does not advertise a home page"
        val section = provider.mainPage.firstOrNull() ?: return "Provider declares no home page sections"
        val request = MainPageRequest(section.name, section.data, section.horizontalImages)
        val response = provider.getMainPage(1, request) ?: return "getMainPage returned no response"
        return if (response.items.any { shelf -> shelf.list.any { it.name.isNotBlank() } }) {
            null
        } else {
            "First home page returned no titled items"
        }
    }
}
