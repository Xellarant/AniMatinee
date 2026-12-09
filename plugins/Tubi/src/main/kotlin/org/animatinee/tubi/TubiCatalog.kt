// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.tubi

import java.net.URI
import java.net.URISyntaxException
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

internal data class TubiCard(
    val id: String,
    val url: String,
    val title: String,
    val posterUrl: String?,
    val season: Int? = null,
    val episode: Int? = null,
)

internal data class TubiDetails(
    val title: String,
    val description: String?,
    val posterUrl: String?,
    val durationSeconds: Int?,
    val genres: List<String>,
)

internal class TubiCatalog private constructor(private val document: Document, private val page: URI) {
    fun movies(): List<TubiCard> =
        if (page.rawPath.trimEnd('/') == "/movies") cards("movies") else emptyList()

    fun episodes(): List<TubiCard> =
        if (titlePath.matchEntire(page.rawPath)?.groupValues?.get(1) == "series") cards("tv-shows") else emptyList()

    fun details(): TubiDetails? {
        if (!titlePath.matches(page.rawPath)) return null
        fun meta(name: String) = document.selectFirst("meta[property=$name]")?.attr("content")?.takeIf { it.isNotBlank() }
        val title = meta("og:title") ?: return null
        return TubiDetails(
            title, meta("og:description"), meta("og:image")?.let(::imageUrl),
            meta("video:duration")?.toIntOrNull()?.takeIf { it > 0 },
            document.select("meta[property=video:tag]").map { it.attr("content").trim() }.filter { it.isNotEmpty() }.distinct(),
        )
    }

    private fun cards(kind: String): List<TubiCard> {
        // Text-only navigation and footer links use the same URL patterns as real titles.
        return document.select("a[href]:has(img)").mapNotNull { link ->
            val ref = uri(link.attr("href")) ?: return@mapNotNull null
            if (ref.rawPath.orEmpty().split('/').any { it == "." || it == ".." }) return@mapNotNull null
            val resolved = page.resolve(ref)
            if (!isTubi(resolved)) return@mapNotNull null
            val (type, id, slug) = titlePath.matchEntire(resolved.rawPath)?.destructured ?: return@mapNotNull null
            if (type != kind) return@mapNotNull null
            val image = link.selectFirst("img") ?: return@mapNotNull null
            val label = link.attr("title").trim().ifEmpty { image.attr("alt").trim() }
            if (label.isEmpty()) return@mapNotNull null
            val numbers = if (kind == "tv-shows") episodeLabel.find(label) else null
            TubiCard(
                id, "https://tubitv.com/$type/$id/$slug", label, imageUrl(image.attr("src")),
                numbers?.groupValues?.get(1)?.toIntOrNull(), numbers?.groupValues?.get(2)?.toIntOrNull(),
            )
        }.distinctBy { it.id }
    }

    private fun imageUrl(value: String): String? {
        val ref = uri(value) ?: return null
        return page.resolve(ref).takeIf {
            it.scheme.equals("https", true) && it.host != null && it.rawUserInfo == null && it.fragment == null
        }?.toString()
    }

    companion object {
        private val titlePath = Regex("""/(movies|series|tv-shows)/([0-9]+)/([a-zA-Z0-9][a-zA-Z0-9_-]*)/?""")
        private val episodeLabel = Regex("""^S(\d+):E(\d+)\b""")

        fun parse(html: String, finalUrl: String): TubiCatalog? {
            val page = uri(finalUrl)?.takeIf(::isTubi) ?: return null
            return TubiCatalog(Jsoup.parse(html, finalUrl), page)
        }

        private fun isTubi(url: URI) = url.scheme.equals("https", true) && url.host.equals("tubitv.com", true) &&
            url.rawUserInfo == null && (url.port == -1 || url.port == 443)

        private fun uri(value: String): URI? = try {
            value.takeIf { it.isNotBlank() }?.let { URI(it) }
        } catch (_: URISyntaxException) {
            null
        }
    }
}
