// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.cineverse

import java.net.URI
import java.net.URISyntaxException

/**
 * Public, credential-free URLs used by the host-level Cineverse WebView handoff.
 *
 * The plugin cannot create an Activity or WebView through MainAPI. It can,
 * however, place a validated publisher watch page in the movie/episode data
 * passed to loadLinks. A host integration can consume that value before native
 * link extraction and load it in its embedded WebView.
 */
internal object CineverseWebView {
    private val idPattern = Regex("[A-Za-z0-9_-]+")
    private val slugDelimiters = Regex("[^\\p{L}\\p{N}]+")

    fun episodeUrl(brand: CineverseBrand, id: String, title: String): String? {
        if (!idPattern.matches(id) || title.isBlank()) return null
        val slug = title.trim().replace(slugDelimiters, "-").trim('-')
        if (slug.isBlank() || slug.any { it.isISOControl() || it == '\\' }) return null
        return "${brand.baseUrl}/watch/$id/$slug?vod_type="
            .takeIf { isAllowedWatchUrl(brand, it) }
    }

    fun movieUrl(brand: CineverseBrand, detailUrl: String): String? {
        val uri = parse(detailUrl) ?: return null
        if (!sameHost(uri, brand) || uri.rawQuery != null || uri.rawFragment != null) return null
        val parts = pathParts(uri) ?: return null
        if (parts.size != 4 || parts[1] != "details" || !idPattern.matches(parts[2]) ||
            !safePathPart(parts[3])
        ) return null
        return "${brand.baseUrl}/watch/${parts[2]}/${parts[3]}?vod_type="
            .takeIf { isAllowedWatchUrl(brand, it) }
    }

    /**
     * Accept new watch-page bookmarks and safely migrate old detail-page movie
     * bookmarks. Episode detail fragments remain safe website fallbacks until a
     * host migration can rehydrate their episode title.
     */
    fun playbackUrl(brand: CineverseBrand, data: String): String? {
        if (isAllowedWatchUrl(brand, data)) return data
        val uri = parse(data) ?: return null
        if (!sameHost(uri, brand) || uri.rawQuery != null) return null
        return movieUrl(brand, data) ?: data.takeIf {
            isAllowedDetailUrl(brand, it) || isAllowedLegacyEpisodeUrl(brand, it)
        }
    }

    private fun isAllowedWatchUrl(brand: CineverseBrand, value: String): Boolean {
        val uri = parse(value) ?: return false
        if (!sameHost(uri, brand) || uri.rawFragment != null ||
            uri.rawQuery != "vod_type="
        ) return false
        val parts = pathParts(uri) ?: return false
        if (parts.size != 4) return false
        return parts[1] == "watch" && idPattern.matches(parts[2]) && safePathPart(parts[3])
    }

    private fun isAllowedDetailUrl(brand: CineverseBrand, value: String): Boolean {
        val uri = parse(value) ?: return false
        if (!sameHost(uri, brand) || uri.rawFragment != null || uri.rawQuery != null) return false
        return isDetailPath(brand, uri)
    }

    private fun isAllowedLegacyEpisodeUrl(brand: CineverseBrand, value: String): Boolean {
        val uri = parse(value) ?: return false
        val fragment = uri.rawFragment ?: return false
        if (!sameHost(uri, brand) || uri.rawQuery != null ||
            !fragment.matches(Regex("episode=[A-Za-z0-9_-]+"))
        ) return false
        return isDetailPath(brand, uri)
    }

    private fun isDetailPath(brand: CineverseBrand, uri: URI): Boolean {
        val parts = pathParts(uri) ?: return false
        return parts.size == 4 && parts[1] == "details" && idPattern.matches(parts[2]) &&
            safePathPart(parts[3])
    }

    private fun pathParts(uri: URI): List<String>? {
        val path = uri.path.orEmpty()
        if (!path.startsWith("/") || path.endsWith("//")) return null
        return path.removeSuffix("/").split('/')
    }

    private fun sameHost(uri: URI, brand: CineverseBrand): Boolean =
        uri.scheme.equals("https", true) && uri.host.equals(URI(brand.baseUrl).host, true) &&
            uri.port in setOf(-1, 443) && uri.rawUserInfo == null

    private fun safePathPart(part: String): Boolean =
        part.isNotBlank() && part != "." && part != ".." && '\\' !in part &&
            '%' !in part && part.none(Char::isISOControl)

    private fun parse(value: String): URI? = try {
        URI(value)
    } catch (_: URISyntaxException) {
        null
    }
}
