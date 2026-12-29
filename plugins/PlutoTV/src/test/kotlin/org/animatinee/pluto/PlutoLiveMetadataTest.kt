// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.pluto

import com.lagradost.cloudstream3.TvSeriesLoadResponse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class PlutoLiveMetadataTest {
    @Test(timeout = 120_000)
    fun searchLoadsSameSeriesWithArtworkPlotAndEpisodeBookmark() = runBlocking<Unit> {
        assumeTrue("Requires the public US catalog", System.getenv("PLUTO_LIVE_METADATA") == "1")
        val provider = PlutoProvider()
        val query = "Yu-Gi-Oh!"
        val seriesPrefix = "https://pluto.tv/#animatinee-vod/series/"
        val hit = provider.search(query).firstOrNull {
            it.name.contains(query, ignoreCase = true) && it.url.startsWith(seriesPrefix)
        } ?: throw AssertionError("No matching Pluto series in the current region")
        val series = provider.load(hit.url) as? TvSeriesLoadResponse
            ?: throw AssertionError("Search result did not load as a series")
        assertEquals(hit.url, series.url)
        assertEquals(hit.name, series.name)
        assertTrue("Missing plot", !series.plot.isNullOrBlank())
        assertTrue("Missing HTTPS artwork", series.posterUrl?.startsWith("https://") == true)
        val bookmark = Regex(Regex.escape(hit.url) + "/episode/[A-Za-z0-9_-]{1,128}")
        assertTrue("No named episode with a bookmark for this series", series.episodes.any {
            !it.name.isNullOrBlank() && bookmark.matches(it.data)
        })
    }
}
