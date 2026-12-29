// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveWatchRedirectTest {
    @Test fun canonicalRedirectPreservesEachAffectedEpisode() {
        for (path in listOf("21/ep-1", "21/ep-2", "1535/ep-1", "176496/ep-1")) {
            assertTrue(canonicalWatchRedirect(AniWaveStage.WATCH,
                "https://aniwave.bz/watch/$path", "https://aniwave.cx/watch/$path"))
        }
    }

    @Test fun noOtherFrameOriginOrEpisodeIsTrusted() {
        val from = "https://aniwave.bz/watch/21/ep-1"
        val to = "https://aniwave.cx/watch/21/ep-1"
        assertFalse(canonicalWatchRedirect(AniWaveStage.FRAME, from, to))
        assertFalse(canonicalWatchRedirect(AniWaveStage.WATCH, to, from))
        for (bad in listOf(
            to + "?next=other", to + "#fragment", to.replace("21", "22"), to.replace("ep-1", "ep-2"),
            to.replace("https:", "http:"), to.replace(".cx", ".cx.example"),
            to.replace(".cx", ".cx:8443"), to.replace("aniwave", "user@aniwave"),
        )) assertFalse(canonicalWatchRedirect(AniWaveStage.WATCH, from, bad))
        assertFalse(canonicalWatchRedirect(AniWaveStage.WATCH,
            "https://aniwave.bz/api/p", "https://aniwave.cx/api/p"))
    }
}
