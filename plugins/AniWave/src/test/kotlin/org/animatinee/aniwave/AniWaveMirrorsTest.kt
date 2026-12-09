// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AniWaveMirrorsTest {
    private val episode = "https://aniwave.si/example-episode-1/"
    private val blogger = "https://www.blogger.com/video.g?token="
    private val media = "https://fixture.googlevideo.com/videoplayback?file="

    private fun option(label: String, url: String): String {
        val value = """<iframe src="$url"></iframe>""".encodeUtf8().base64()
        return """<option value="$value">$label</option>"""
    }

    private fun episodePage(selected: String, options: String) = """
        <div id="pembed"><iframe src="$selected"></iframe></div>
        <select class="mirror" name="mirror">$options</select>
    """.trimIndent()

    private fun playerPage(vararg ids: String): String {
        val mapper = ObjectMapper()
        val formats = ids.map { mapOf("url" to "$media$it", "audioChannels" to 2, "height" to 720, "mimeType" to "video/mp4") }
        val response = mapper.writeValueAsString(mapOf("streamingData" to mapOf("formats" to formats)))
        val data = "%.@.null,null,null,null,null,null,null,[1,null,[],null,null,null,false,${mapper.writeValueAsString(response)}]]"
        return """<c-wiz data-p="${data.replace("&", "&amp;").replace("\"", "&quot;")}"></c-wiz>"""
    }

    @Test
    fun distinctSupportedOptionsSurviveUnreachableSelectedPlayer() = runBlocking {
        val dead = blogger + "unavailable"
        val first = blogger + "first"
        val second = blogger + "second"
        val markup = episodePage(dead, listOf(
            option("Selected", dead), option("HD-1", first), option("HD-2", first),
            option("Backup", second), option("Other", "https://www.blogger.com.invalid/video.g"),
            option("Credentials", "https://user@www.blogger.com/video.g"), """<option value="%%%"></option>""",
        ).joinToString(""))
        val requests = ConcurrentLinkedQueue<String>()
        val streams = AniWavePlayback { url ->
            requests.add(url)
            when (url) {
                episode -> markup
                dead -> throw IOException("expired")
                first -> playerPage("common", "one")
                second -> playerPage("common", "two")
                else -> error("Unexpected host")
            }
        }.resolve(episode)
        assertEquals(listOf(episode, dead, first, second).sorted(), requests.sorted())
        assertEquals(listOf(
            AniWaveStream(media + "common", 720, "HD-1"),
            AniWaveStream(media + "one", 720, "HD-1"),
            AniWaveStream(media + "two", 720, "Backup"),
        ), streams)
    }

    @Test
    fun unsupportedDefaultStillResolvesAnAdvertisedSupportedAlternative() = runBlocking {
        val good = blogger + "good"
        val streams = AniWavePlayback { url ->
            when (url) {
                episode -> episodePage("https://unsupported.example/embed", option("HD-2", good))
                good -> playerPage("working")
                else -> error("Unexpected player request")
            }
        }.resolve(episode)
        assertEquals(listOf(AniWaveStream(media + "working", 720, "HD-2")), streams)
    }

    @Test
    fun protocolRelativePlayersResolveAgainstTheEpisodeAndRetainAuthorityChecks() = runBlocking {
        val good = blogger + "relative"
        val markup = episodePage(good.removePrefix("https:"), listOf(
            option("HD-1", good),
            option("Invalid credentials", "//user@www.blogger.com/video.g"),
            option("Unrelated", "//www.blogger.com.invalid/video.g"),
        ).joinToString(""))
        val requests = mutableListOf<String>()
        val streams = AniWavePlayback { url ->
            requests.add(url)
            if (url == episode) markup else playerPage("video")
        }.resolve(episode)
        assertEquals(listOf(episode, good), requests)
        assertEquals(listOf(AniWaveStream(media + "video", 720, "HD-1")), streams)
    }

    @Test
    fun cancellationIsNotTreatedAsAnUnavailableMirror() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                AniWavePlayback { url ->
                    if (url == episode) episodePage(blogger + "first", "") else throw CancellationException("closed")
                }.resolve(episode)
            }
        }
    }
}
