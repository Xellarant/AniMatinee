// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.checks

import com.fasterxml.jackson.databind.ObjectMapper
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reviewed user-facing requirements, independent of production enums and configuration. */
class EstablishedFeaturesTest {
    private data class Required(val types: Set<String>, val shelves: Map<String, String>)
    private val anime = setOf("Anime", "AnimeMovie", "OVA")
    private val mixed = setOf("Movie", "TvSeries", "Anime", "AnimeMovie")
    private val established = mapOf(
        "AniWave" to mapOf("AniWave" to Required(anime, mapOf(
            "DUBBED" to "English Dubbed",
            "CX_CLASSICS" to "Anime Classics",
            "CX_TRENDING" to "Trending on AniWave.cx",
            "CX_UPDATED_SUB" to "Recently Subbed on AniWave.cx",
            "ECCHI" to "Ecchi",
            "EROTICA" to "Erotica",
        ))),
        "PlutoTV" to mapOf("Pluto TV" to Required(mixed, mapOf("vod" to "On demand"))),
        "Cineverse" to mapOf(
            "RetroCrush" to Required(mixed, mapOf("catalog" to "Catalog preview (website playback)")),
            "Midnight Pulp" to Required(mixed, mapOf("catalog" to "Catalog preview (website playback)")),
        ),
    )

    @Test fun packagedProvidersRetainEstablishedCategoriesAndCapabilities() {
        val entry = File(checkNotNull(System.getProperty("animatinee.entry")))
        val module = ObjectMapper().readTree(entry).required("internalName").asText().orEmpty()
        // The disposable CI fixture is never part of the published provider inventory.
        if (module == "SmokeProvider") return
        val required = established[module] ?: throw AssertionError("No reviewed feature baseline for module $module")
        val registered = ProviderDiscovery.fromPackage()
        for ((name, features) in required) {
            val matches = registered.filter { it.name == name }
            assertEquals("$module lost or duplicated established provider $name", 1, matches.size)
            val provider = matches.single()
            assertEquals("$name lost its English metadata setting", "en", provider.lang)
            assertTrue("$name lost its home page", provider.hasMainPage)
            val types = provider.supportedTypes.map { it.name }.toSet()
            assertTrue("$name lost supported content types: ${features.types - types}", types.containsAll(features.types))
            for ((key, label) in features.shelves) {
                val shelves = provider.mainPage.filter { it.data == key }
                assertEquals("$name lost or duplicated established shelf $key ($label)", 1, shelves.size)
                assertEquals("$name renamed established shelf $key", label, shelves.single().name)
            }
        }
        // Required entries are a minimum: adding providers, categories or types remains supported.
    }
}
