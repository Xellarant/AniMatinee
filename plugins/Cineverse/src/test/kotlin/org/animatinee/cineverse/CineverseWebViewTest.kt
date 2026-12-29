// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.cineverse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CineverseWebViewTest {
    private val retro = CineverseBrand.RETROCRUSH

    @Test
    fun episodeBookmarkUsesThePublicWatchPage() {
        assertEquals(
            "https://www.retrocrush.tv/watch/DMR00001415/The-Birth-of-Astro-Boy?vod_type=",
            CineverseWebView.episodeUrl(retro, "DMR00001415", "The Birth of Astro Boy"),
        )
    }

    @Test
    fun movieDetailBookmarkBecomesAWatchPage() {
        assertEquals(
            "https://www.retrocrush.tv/watch/DMR00001415/The-Birth-of-Astro-Boy?vod_type=",
            CineverseWebView.movieUrl(
                retro,
                "https://www.retrocrush.tv/details/DMR00001415/The-Birth-of-Astro-Boy",
            ),
        )
    }

    @Test
    fun oneTrailingSlashIsAcceptedAndCanonicalized() {
        val detail = "https://www.retrocrush.tv/details/DMR00001415/The-Birth-of-Astro-Boy/"
        assertEquals(
            "https://www.retrocrush.tv/watch/DMR00001415/The-Birth-of-Astro-Boy?vod_type=",
            CineverseWebView.movieUrl(retro, detail),
        )
        assertEquals(
            "https://www.retrocrush.tv/watch/DMR00001415/The-Birth-of-Astro-Boy?vod_type=",
            CineverseWebView.playbackUrl(retro, detail),
        )
    }

    @Test
    fun doubleTrailingSlashIsRejected() {
        val detail = "https://www.retrocrush.tv/details/DMR00001415/The-Birth-of-Astro-Boy//"
        assertNull(CineverseWebView.movieUrl(retro, detail))
        assertNull(CineverseWebView.playbackUrl(retro, detail))
    }

    @Test
    fun foreignOrCredentialBearingUrlsAreRejected() {
        assertNull(CineverseWebView.playbackUrl(retro, "https://example.com/watch/id/title?vod_type="))
        assertNull(
            CineverseWebView.playbackUrl(
                retro,
                "https://www.retrocrush.tv/watch/id/title?vod_type=&unexpected=1",
            ),
        )
        assertNull(
            CineverseWebView.playbackUrl(
                retro,
                "https://user:pass@www.retrocrush.tv/watch/id/title?vod_type=",
            ),
        )
    }

    @Test
    fun encodedPathSeparatorsAndTraversalAreRejected() {
        assertNull(
            CineverseWebView.playbackUrl(
                retro,
                "https://www.retrocrush.tv/watch/DMR00001415/The-Birth%2Fof-Astro-Boy?vod_type=",
            ),
        )
        assertNull(
            CineverseWebView.movieUrl(
                retro,
                "https://www.retrocrush.tv/details/DMR00001415/..%2Fother-title",
            ),
        )
    }

    @Test
    fun alreadyValidatedWatchPageIsPreserved() {
        val url = "https://www.retrocrush.tv/watch/DMR00001415/The-Birth-of-Astro-Boy?vod_type="
        assertEquals(url, CineverseWebView.playbackUrl(retro, url))
    }

    @Test
    fun legacyEpisodeBookmarkRemainsAValidatedWebsiteFallback() {
        val url = "https://www.retrocrush.tv/details/DMR00001413/Astro-Boy-(1963)#episode=DMR00001415"
        assertEquals(url, CineverseWebView.playbackUrl(retro, url))
    }
}
