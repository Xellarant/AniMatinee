// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.cineverse

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CineverseShelfTest {
    private val brand = CineverseBrand.MIDNIGHT_PULP
    private val host = brand.baseUrl
    private fun id(n: Int) = n.toString(16).padStart(24, '0')
    private fun canonical(n: Int) = "$host/details/title-$n/Published-$n"

    private fun script(data: String) = """<script id="__NEXT_DATA__" type="application/json">$data</script>"""

    private fun home(ids: List<String>): String {
        val filter = """{\"ids\":\"${ids.joinToString(",")}\"}"""
        val shelf = """{"type":"JTV_LEAF","name":"Free Movies!","filter_value":"$filter"}"""
        return script("""{"props":{"pageProps":{"initialState":{"dmsData":{"navdata":{"subCategories":[$shelf]}}}}}}""")
    }

    private fun sitemap(count: Int) = (1..count).joinToString("", "<urlset>", "</urlset>") { n ->
        "<url><loc>$host/watch/title-$n/Published-$n</loc></url>"
    }

    private fun detail(n: Int, alias: String = id(n), tier: String = "free") = script(
        """{"props":{"pageProps":{"itemDetailsData":{"id":"$alias","item_id":"title-$n","title":"Published $n",
            "subscriber_type":"$tier","type":"vod","thumb_port_hd":"https://cdn.matchpoint.tv/$n.jpg"}}}}"""
    )

    @Test
    fun nativeShelfKeepsItsSecondPageAndCanonicalPreviewBookmarksWithinTheRequestLimit() = runBlocking {
        val requests = mutableListOf<String>()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val client = CineverseClient(brand) { url ->
            requests += url
            when (url) {
                host -> home((1..20).map(::id))
                "$host/sitemap-movies-shows.xml" -> sitemap(21)
                else -> {
                    val concurrent = active.incrementAndGet()
                    peak.updateAndGet { maxOf(it, concurrent) }
                    try { delay(3) } finally { active.decrementAndGet() }
                    val key = url.substringAfterLast('/')
                    val n = if (key.startsWith("Published-")) key.substringAfter('-').toInt() else key.toInt(16)
                    detail(n, tier = if (n == 2) "paid" else "free")
                }
            }
        }
        val one = async { client.shelfPage(1) }
        val same = async { client.shelfPage(1) }
        val first = one.await()
        assertEquals(first, same.await())
        assertEquals(12, requests.count { "/details/" in it })
        assertEquals((1..12).filterNot { it == 2 }.map(::canonical), first.titles.map { it.url })
        assertEquals("https://cdn.matchpoint.tv/1.jpg", first.titles.first().posterUrl)
        assertEquals(first.titles.first(), client.lookup(canonical(1))?.title)
        assertFalse(requests.contains(canonical(1)))
        assertEquals((13..20).map(::canonical), client.shelfPage(2).titles.map { it.url })
        assertEquals(listOf(canonical(21)), client.shelfPage(3).titles.map { it.url })
        assertEquals(listOf(canonical(21)), client.search("Published 21").map { it.url })
        assertEquals(6, peak.get())
        assertEquals(1, requests.count { it == host })
    }

    @Test
    fun sparseCuratedShelfLeavesTheLastUnrequestedCandidateForScrolling() = runBlocking {
        val requestedTitles = mutableListOf<String>()
        val client = CineverseClient(brand) { url ->
            when (url) {
                host -> home((1..11).map(::id))
                "$host/sitemap-movies-shows.xml" -> sitemap(36)
                else -> {
                    requestedTitles.add(url)
                    val key = url.substringAfterLast('/')
                    val n = if (key.startsWith("Published-")) key.substringAfter('-').toInt() else key.toInt(16)
                    detail(n, tier = if (n == 1 || n == 13 || n == 15) "free" else "paid")
                }
            }
        }
        val first = client.shelfPage(1)
        assertTrue(first.hasNext)
        assertEquals(23, requestedTitles.size)
        val second = client.shelfPage(2)
        assertEquals(setOf(canonical(1), canonical(13), canonical(15)),
            (first.titles + second.titles).map { it.url }.toSet())
    }

    @Test
    fun mismatchedIdentityAndUnlistedAliasesCannotReplaceSitemapTitles() = runBlocking {
        val client = CineverseClient(brand) { url ->
            when (url) {
                host -> home(listOf(id(1), id(2), "foreign/example"))
                "$host/sitemap-movies-shows.xml" -> sitemap(2)
                "$host/details/${id(1)}/${id(1)}" -> detail(1, alias = id(99))
                "$host/details/${id(2)}/${id(2)}" -> detail(99, alias = id(2))
                canonical(1) -> detail(1, tier = "paid")
                canonical(2) -> detail(2)
                else -> error("Unexpected request: $url")
            }
        }
        val result = client.shelfPage(1)
        assertEquals(listOf(canonical(2)), result.titles.map { it.url })
        assertFalse(result.hasNext)
    }

    @Test
    fun temporaryFailuresRetryAnEmptyPageAndKeepHealthySiblingCards() {
        var recovering = false
        val client = CineverseClient(brand) { url ->
            when (url) {
                host -> home(listOf(id(1), id(2)))
                "$host/sitemap-movies-shows.xml" -> sitemap(2)
                "$host/details/${id(2)}/${id(2)}", canonical(2) ->
                    if (!recovering) throw IOException("Service unavailable") else detail(2)
                else -> throw IOException("Service unavailable")
            }
        }
        assertThrows(IOException::class.java) { runBlocking { client.shelfPage(1) } }
        recovering = true
        runBlocking {
            val result = client.shelfPage(1)
            assertEquals(listOf(canonical(2)), result.titles.map { it.url })
            assertTrue(result.titles.single().posterUrl.orEmpty().endsWith("/2.jpg"))
        }
    }
}
