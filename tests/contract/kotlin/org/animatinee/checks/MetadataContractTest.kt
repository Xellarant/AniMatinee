package org.animatinee.checks

import com.fasterxml.jackson.databind.ObjectMapper
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataContractTest {
    @Test
    fun generatedCatalogueMatchesRegisteredProviders() {
        val metadata = ObjectMapper().readTree(File(System.getProperty("animatinee.entry")))
        val providers = ProviderDiscovery.fromPackage()
        val languages = providers.map { it.lang }.toSet()
        assertTrue("Every registered provider needs a language", languages.none { it.isBlank() })
        val expectedLanguage = languages.singleOrNull() ?: "universal"
        assertEquals("Runtime lang differs from Gradle language", expectedLanguage, metadata.required("language").asText())
        assertTrue("Every registered provider needs supportedTypes", providers.all { it.supportedTypes.isNotEmpty() })
        val runtimeTypes = providers.flatMap { it.supportedTypes }.map { it.name }.toSet()
        val declaredTypes = metadata.required("tvTypes").map { it.asText() }
        assertEquals("Duplicate tvTypes", declaredTypes.size, declaredTypes.distinct().size)
        assertEquals("Runtime supportedTypes differ from Gradle tvTypes", runtimeTypes, declaredTypes.toSet())
    }
}
