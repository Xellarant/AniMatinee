// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWavePlaybackTest {
    private val episode = "https://aniwave.si/example-episode-1-english-subbed/"
    private val player = "https://www.blogger.com/video.g?token=fixture"
    private val cdn = "https://fixture.googlevideo.com/videoplayback"

    private fun watchPage(embed: String) =
        """<iframe src="https://unrelated.invalid/"></iframe><div id="pembed"><iframe src="$embed"></iframe></div>"""

    // Keep the two JSON layers and HTML attribute escaping seen in the guest player.
    // Fixture URLs are inert. No live CDN signatures are stored in the test.
    private fun playerPage(response: String): String {
        val quoted = ObjectMapper().writeValueAsString(response)
        val payload = "%.@.null,null,null,null,null,null,null,[1,null,[],null,null,null,false,$quoted]]"
        val attribute = payload.replace("&", "&amp;").replace("\"", "&quot;")
        return """<c-wiz data-p="$attribute"></c-wiz>"""
    }

    @Test
    fun resolvesCombinedFormatsAndRefreshesSignedUrlsOnEachLoad() = runBlocking {
        var loads = 0
        val resolver = AniWavePlayback { url ->
            when (url) {
                episode -> watchPage(player)
                player -> {
                    loads++
                    playerPage("""{"streamingData":{"formats":[
                        {"url":"$cdn?load=$loads\u0026quality=hd","mimeType":"video/mp4; codecs=\"avc1, mp4a\"","audioChannels":2,"height":720},
                        {"url":"$cdn?load=$loads\u0026quality=hd","mimeType":"video/mp4","audioChannels":2,"height":720},
                        {"url":"$cdn?silent","mimeType":"video/mp4","height":1080},
                        {"url":"https://fixture.googlevideo.com.invalid/videoplayback","mimeType":"video/mp4","audioChannels":2},
                        {"url":"$cdn?audio","mimeType":"audio/mp4","audioChannels":2}
                    ]}}""")
                }
                else -> error("Unexpected request")
            }
        }
        assertEquals(listOf(AniWaveStream("$cdn?load=1&quality=hd", 720)), resolver.resolve(episode))
        assertEquals(listOf(AniWaveStream("$cdn?load=2&quality=hd", 720)), resolver.resolve(episode))
    }

    @Test
    fun skipsUnsupportedEmbedsAndRejectsOtherOriginsBeforeFetching() = runBlocking {
        val requested = mutableListOf<String>()
        val resolver = AniWavePlayback { url ->
            requested += url
            watchPage("https://fembed.co/example")
        }
        for (url in listOf("https://aniwave.si.invalid/path", "http://aniwave.si/path", "https://user@aniwave.si/path")) {
            assertTrue(resolver.resolve(url).isEmpty())
        }
        assertTrue(resolver.resolve(episode).isEmpty())
        assertEquals(listOf(episode), requested)
    }

    @Test
    fun malformedUnavailableOrAdBackedPlayersYieldNoNativeLinks() = runBlocking {
        val streams = """"streamingData":{"formats":[{"url":"$cdn","mimeType":"video/mp4","audioChannels":2}]}"""
        for (page in listOf(
            "<html>Unavailable</html>",
            """<c-wiz data-p="%.@.broken"></c-wiz>""",
            playerPage("not JSON"),
            playerPage("""{$streams,"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""),
            playerPage("""{$streams,"adPlacements":[{}]}"""),
        )) {
            assertTrue(AniWavePlayback { if (it == episode) watchPage(player) else page }.resolve(episode).isEmpty())
        }
    }
}
