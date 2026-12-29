// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class AniWaveLivePlaybackTest(
    private val label: String, private val bookmark: String, private val number: Int,
    private val dubbed: Boolean, private val directBookmark: Boolean,
) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = listOf<Array<Any>>(
            arrayOf("stream title / One Piece 1 sub", "https://aniwaves.stream/watch/one-piece-81553#sub", 1, false, false),
            arrayOf("stream episode / One Piece 2 dub", "https://aniwaves.stream/watch/one-piece-81553/ep-2#dub", 2, true, true),
            arrayOf("bz alias / One Piece 2 sub", "https://aniwave.bz/watch/one-piece-21/ep-2#sub", 2, false, false),
            arrayOf("classic / Death Note 1 sub", "https://aniwave.cx/watch/death-note-1535/ep-1#sub", 1, false, false),
            arrayOf("season / Solo Leveling 2 episode 1 dub", "https://aniwave.cx/watch/solo-leveling-season-2-176496/ep-1#dub", 1, true, false),
        ).let { cases ->
            if (System.getenv("ANIMATINEE_GHOST_LIVE") == "1") cases + listOf(arrayOf<Any>(
                "catalog fallback / Ghost Meets Gal 1 dub", "https://aniwave.cx/watch/ghost-meets-gal-214703/ep-1#dub", 1, true, false,
            )) else cases
        }
    }

    @Test(timeout = 180_000)
    fun bookmarkReachesMediaAndCaptions() {
        assumeTrue("Explicit live playback check", System.getenv("ANIMATINEE_PLAYBACK_LIVE") == "1")
        val client = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
        try {
            runBlocking {
                withTimeout(150_000) {
                    val provider = AniWaveProvider()
                    val detail = provider.load(bookmark) as AnimeLoadResponse
                    val episode = detail.episodes.values.flatten().singleOrNull { it.episode == number }
                    assertTrue("$label: catalog does not list the requested episode", episode != null)
                    val links = mutableListOf<ExtractorLink>()
                    val captions = mutableListOf<SubtitleFile>()
                    assertTrue("$label: resolver returned no links", provider.loadLinks(
                        if (directBookmark) bookmark else checkNotNull(episode).data, false, captions::add, links::add,
                    ))
                    assertTrue("$label: no video links", links.isNotEmpty())
                    assertTrue("$label: audio edition changed", links.all { it.name.contains(if (dubbed) "English dub" else "Subbed") })

                    fun request(url: String, headers: Map<String, String>, referer: String = "", range: Boolean = false): Request {
                        val builder = Request.Builder().url(url)
                        headers.forEach { (name, value) -> builder.header(name, value) }
                        if (referer.isNotBlank()) builder.header("Referer", referer)
                        if (range) builder.header("Range", "bytes=0-1023")
                        return builder.build()
                    }

                    fun playbackClient(link: ExtractorLink): OkHttpClient = client.newBuilder().apply {
                        provider.getVideoInterceptor(link)?.let(::addInterceptor)
                        addInterceptor { chain ->
                            chain.proceed(chain.request()).also {
                                if (it.code == 502 || it.code == 504) println("$label: gateway HTTP ${it.code}")
                            }
                        }
                    }.build()

                    suspend fun playlist(
                        playback: OkHttpClient,
                        url: String,
                        headers: Map<String, String>,
                        referer: String,
                    ): String = aniWaveFetch(AniWaveStage.MANIFEST, url) {
                        playback.newCall(request(url, headers, referer)).execute().use {
                            it.requireAniWaveSuccess(AniWaveStage.MANIFEST)
                            assertTrue("$label: oversized HLS playlist", !it.body.source().request(512 * 1024 + 1L))
                            it.body.string().also { body ->
                                assertTrue("$label: invalid HLS playlist", body.trimStart().startsWith("#EXTM3U"))
                            }
                        }
                    }

                    var checkedHls = false
                    var checkedMp4 = false
                    for (link in links) {
                        if (link.type == ExtractorLinkType.M3U8 && !checkedHls) {
                            checkedHls = true
                            val playback = playbackClient(link)
                            var manifestUrl = link.url
                            var manifest = playlist(playback, manifestUrl, link.headers, link.referer)
                            if (manifest.contains("#EXT-X-STREAM-INF")) {
                                val variant = manifest.lineSequence().map(String::trim)
                                    .first { it.isNotEmpty() && !it.startsWith('#') }
                                manifestUrl = URI(manifestUrl).resolve(variant).toString()
                                manifest = playlist(playback, manifestUrl, link.headers, link.referer)
                            }
                            val segments = manifest.lineSequence().map(String::trim)
                                .filter { it.isNotEmpty() && !it.startsWith('#') }.toList()
                            assertTrue("$label: fewer than two media segments", segments.size >= 2)
                            // Read a small prefix, including a later segment with a normal Range request.
                            // Device decoding, seeking and resume remain manual tests.
                            for ((index, segment) in listOf(segments.first(), segments[segments.size / 2]).withIndex()) {
                                val url = URI(manifestUrl).resolve(segment).toString()
                                aniWaveFetch(AniWaveStage.MEDIA, url) {
                                    playback.newCall(request(url, link.headers, link.referer, range = index == 1)).execute().use {
                                        it.requireAniWaveSuccess(AniWaveStage.MEDIA)
                                        val prefix = it.body.source().readByteArray(1024)
                                        val transportStream = listOf(0, 188, 376).all { offset ->
                                            prefix.size > offset && prefix[offset] == 0x47.toByte()
                                        }
                                        val mp4Box = if (prefix.size >= 8) {
                                            prefix.copyOfRange(4, 8).toString(Charsets.US_ASCII)
                                        } else ""
                                        assertTrue(
                                            "$label: response is not TS/fMP4 media",
                                            transportStream || mp4Box in setOf("ftyp", "styp", "moof", "sidx"),
                                        )
                                        if (it.code == 206) {
                                            assertTrue(
                                                "$label: invalid range response",
                                                it.header("Content-Range").orEmpty().startsWith("bytes 0-1023/"),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (link.type == ExtractorLinkType.VIDEO && !checkedMp4) {
                            checkedMp4 = true
                            val playback = playbackClient(link)
                            aniWaveFetch(AniWaveStage.MEDIA, link.url) {
                                playback.newCall(request(link.url, link.headers, link.referer, range = true)).execute().use {
                                    it.requireAniWaveSuccess(AniWaveStage.MEDIA)
                                    val prefix = it.body.source().readByteArray(1024)
                                    val contentType = it.body.contentType()?.let { type -> "${type.type}/${type.subtype}" }.orEmpty()
                                    val mp4Box = if (prefix.size >= 8) {
                                        prefix.copyOfRange(4, 8).toString(Charsets.US_ASCII)
                                    } else ""
                                    assertTrue(
                                        "$label: direct link is not MP4",
                                        contentType.contains("mp4", ignoreCase = true) ||
                                            mp4Box in setOf("ftyp", "styp", "moof", "sidx"),
                                    )
                                    if (it.code == 206) {
                                        assertTrue(
                                            "$label: invalid direct range response",
                                            it.header("Content-Range").orEmpty().startsWith("bytes 0-1023/"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    assertTrue("$label: no HLS or direct-MP4 link was checked", checkedHls || checkedMp4)

                    val english = captions.firstOrNull { it.lang.startsWith("English") }
                    if (!dubbed && !bookmark.contains("aniwaves.stream")) {
                        assertTrue("$label: no English captions for subbed playback", english != null)
                    }
                    val track = english ?: captions.firstOrNull()
                    if (track != null) {
                        val url = track.url
                        aniWaveFetch(AniWaveStage.SUBTITLE, url) {
                            client.newCall(request(url, track.headers.orEmpty())).execute().use {
                                it.requireAniWaveSuccess(AniWaveStage.SUBTITLE)
                                assertTrue("$label: oversized captions", !it.body.source().request(2 * 1024 * 1024 + 1L))
                                val body = it.body.string().trimStart()
                                assertTrue("$label: invalid caption content", body.startsWith("[Script Info]") || body.startsWith("WEBVTT"))
                            }
                        }
                    }
                }
            }
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
