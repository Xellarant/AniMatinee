// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

/**
 * The only place frame player hosts are declared. Playback resolution, the unsupported-host
 * diagnostics and the nightly host probe all read this table, so a rotated domain is one edit.
 * [label] is the diagnostics name and never a URL.
 */
internal enum class AniWaveFrameKind(val label: String) {
    STRM_CX("strm.cx"), MEGA_PLAY("MegaPlay"), VID_CLOUD("VidCloud"), ANI_PM("ani.pm");

    companion object {
        // Fixed order keeps diagnostics messages and the health report stable.
        private val HOSTS: Map<String, AniWaveFrameKind> = linkedMapOf(
            "strm.cx" to STRM_CX,
            "megaplay.buzz" to MEGA_PLAY, "megaplays.se" to MEGA_PLAY,
            "vidwish.live" to MEGA_PLAY, "vidtube.site" to MEGA_PLAY,
            "vidcloud.se" to VID_CLOUD, "vidcloud.co" to VID_CLOUD, "vidcloud.stream" to VID_CLOUD,
            "vidcloud.pro" to VID_CLOUD, "videostr.net" to VID_CLOUD,
            "ani.pm" to ANI_PM,
        )

        fun of(host: String): AniWaveFrameKind? = HOSTS[host]
        fun isHost(host: String): Boolean = HOSTS.containsKey(host)
        fun hosts(): Map<String, String> = HOSTS.mapValues { it.value.label }
    }
}

internal fun frameKind(host: String): AniWaveFrameKind? = AniWaveFrameKind.of(host)
internal fun isFrameHost(host: String): Boolean = AniWaveFrameKind.isHost(host)
internal fun frameHosts(): Map<String, String> = AniWaveFrameKind.hosts()
