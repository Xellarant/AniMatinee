// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.cineverse

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import java.io.InputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class CineverseLivePreviewTest {
    // The spike branch records live evidence. Set CINEVERSE_LIVE_PREVIEWS=1 to repeat it locally.
    private fun enableLiveCheck() {
        assumeTrue(
            System.getenv("CINEVERSE_LIVE_PREVIEWS") == "1" ||
                System.getenv("GITHUB_REF_NAME") == "spike-cineverse-vod" ||
                System.getenv("GITHUB_HEAD_REF") == "spike-cineverse-vod"
        )
    }

    private fun checkImage(label: String, url: String?, landscape: Boolean? = null) {
        val uri = URI(requireNotNull(url) { "Missing $label" })
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        try {
            assertEquals("$label HTTP status", 200, connection.responseCode)
            assertTrue("$label content type", connection.contentType.orEmpty().startsWith("image/"))
            // This test executes on a desktop JVM. Android's compile-time boot classpath
            // omits ImageIO, so resolve the JDK image decoder only inside the live test.
            val decode = Class.forName("javax.imageio.ImageIO").getMethod("read", InputStream::class.java)
            val image = connection.inputStream.use { requireNotNull(decode.invoke(null, it)) { "$label did not decode" } }
            val width = image.javaClass.getMethod("getWidth").invoke(image) as Int
            val height = image.javaClass.getMethod("getHeight").invoke(image) as Int
            assertTrue("Empty $label", width > 1 && height > 1)
            if (landscape != null) {
                val oriented = if (landscape) width > height else width < height
                assertTrue("Wrong orientation for $label", oriented)
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun checkTitle(provider: CineverseProvider, path: String): LoadResponse {
        val title = provider.load(provider.mainUrl + path)
        assertFalse("Missing ${provider.name} synopsis", title.plot.isNullOrBlank())
        checkImage("${provider.name} poster", title.posterUrl, landscape = false)
        checkImage("${provider.name} backdrop", title.backgroundPosterUrl, landscape = true)
        return title
    }

    @Test(timeout = 240_000)
    fun publishedCardsAndTitlePreviewsLoadWithoutSigningIn() {
        enableLiveCheck()
        runBlocking {
            for (brand in CineverseBrand.entries) {
                val provider = CineverseProvider(brand, CineverseClient(brand))
                val section = provider.mainPage.first()
                val home = provider.getMainPage(1, MainPageRequest(section.name, section.data, section.horizontalImages))
                val card = home.items.flatMap { it.list }.first { !it.posterUrl.isNullOrBlank() }
                checkImage("${brand.displayName} home card", card.posterUrl)
                val opened = provider.load(card.url)
                assertEquals("Card opened a different title", card.name, opened.name)
                val path = when (brand) {
                    CineverseBrand.RETROCRUSH -> "/details/DMR00001413/Astro-Boy-(1963)"
                    CineverseBrand.MIDNIGHT_PULP -> "/details/1000000013236/Monster-Squad"
                }
                val series = checkTitle(provider, path) as TvSeriesLoadResponse
                val episode = series.episodes.first { !it.description.isNullOrBlank() }
                assertFalse("Missing episode title", episode.name.isNullOrBlank())
                checkImage("${brand.displayName} episode still", episode.posterUrl, landscape = true)
                if (brand == CineverseBrand.MIDNIGHT_PULP) {
                    checkTitle(provider, "/details/TFD00001092/Santa-Claus-Conquers-the-Martians")
                }
            }
        }
    }
}
