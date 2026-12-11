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

    private fun watch(number: Int) = "https://aniwave.si/example-episode-$number-english-subbed/"

    private fun numberedPage(number: Int, selected: String, options: String, vararg nav: Pair<String, String>): String {
        val links = nav.joinToString("") { (rel, url) -> """<a rel="$rel" href="$url">$rel</a>""" }
        return """
            <link rel="canonical" href="${watch(number)}">
            <article><div class="megavid"><div class="mvelement">
                <h1 class="entry-title">Example Episode $number English Subbed</h1>
                <div class="naveps bignav"><div class="nvs">$links</div></div>
            </div></div>${episodePage(selected, options)}</article>
        """.trimIndent()
    }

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
    fun openingEitherEpisodeFirstSkipsOnlyTheRecordingSharedByNeighbors() = runBlocking {
        val shared = blogger + "shared"
        val third = blogger + "third"
        val fourth = blogger + "fourth"
        val pages = mapOf(
            watch(3) to numberedPage(3, shared, option("HD-2", third), "next" to watch(4)),
            watch(4) to numberedPage(4, fourth, option("HD-1", fourth) + option("Backup", shared), "prev" to watch(3)),
            shared to playerPage("repeated"),
            third to playerPage("three"),
            fourth to playerPage("four"),
        )
        for ((number, expected) in listOf(4 to "four", 3 to "three")) {
            val requests = ConcurrentLinkedQueue<String>()
            val playback = AniWavePlayback { url ->
                requests.add(url)
                pages.getValue(url)
            }
            assertEquals(listOf(media + expected), playback.resolve(watch(number)).map { it.url })
            assertEquals(listOf(watch(3), watch(4), if (number == 3) third else fourth).sorted(), requests.sorted())
        }
    }

    @Test
    fun sharedPlayerAsTheOnlyMirrorReturnsNoLegacyLinkEvenOnFirstOpen() = runBlocking {
        val shared = blogger + "same"
        val pages = mapOf(
            watch(3) to numberedPage(3, shared, option("HD-2", shared), "next" to watch(4)),
            watch(4) to numberedPage(4, shared, option("HD-1", shared), "prev" to watch(3)),
            shared to playerPage("repeated"),
        )
        val requests = ConcurrentLinkedQueue<String>()
        val playback = AniWavePlayback { url ->
            requests.add(url)
            pages.getValue(url)
        }
        assertEquals(emptyList<AniWaveStream>(), playback.resolve(watch(4)))
        assertEquals(listOf(watch(3), watch(4)).sorted(), requests.sorted())
    }

    @Test
    fun unverifiedNeighborsCannotSuppressTheRequestedPlayer() = runBlocking {
        val selected = blogger + "selected"
        val offsite = "https://other.example/example-episode-5-english-subbed/"
        val current = numberedPage(4, selected, "", "prev" to watch(3), "next" to offsite)
        val unusableNeighbors = listOf(
            numberedPage(3, selected, "", "next" to watch(8)),
            numberedPage(2, selected, "", "next" to watch(4)),
            null,
        )
        for (neighbor in unusableNeighbors) {
            val requests = ConcurrentLinkedQueue<String>()
            val playback = AniWavePlayback { url ->
                requests.add(url)
                when (url) {
                    watch(4) -> current
                    watch(3) -> neighbor ?: throw IOException("unavailable neighbor")
                    selected -> playerPage("four")
                    else -> error("Unexpected request")
                }
            }
            assertEquals(listOf(media + "four"), playback.resolve(watch(4)).map { it.url })
            assertEquals(listOf(watch(3), watch(4), selected).sorted(), requests.sorted())
        }
    }

    @Test
    fun aRepeatedVisitResolvesFreshMediaWithoutRefetchingTheNeighborPage() = runBlocking {
        val selected = blogger + "selected"
        var mediaVersion = 0
        val requests = ConcurrentLinkedQueue<String>()
        val playback = AniWavePlayback { url ->
            requests.add(url)
            when (url) {
                watch(4) -> numberedPage(4, selected, "", "prev" to watch(3))
                watch(3) -> numberedPage(3, blogger + "other", "", "next" to watch(4))
                selected -> playerPage("four-${++mediaVersion}")
                else -> error("Unexpected request")
            }
        }
        assertEquals(listOf(media + "four-1"), playback.resolve(watch(4)).map { it.url })
        assertEquals(listOf(media + "four-2"), playback.resolve(watch(4)).map { it.url })
        assertEquals(listOf(watch(3), watch(4), watch(4), selected, selected).sorted(), requests.sorted())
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
