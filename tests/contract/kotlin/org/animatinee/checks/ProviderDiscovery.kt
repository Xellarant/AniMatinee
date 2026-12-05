package org.animatinee.checks

import android.content.ContextWrapper
import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.Plugin
import java.io.File
import java.util.zip.ZipFile

object ProviderDiscovery {
    private val providers by lazy {
        val artifact = File(System.getProperty("animatinee.artifact"))
        val entryPoint = ZipFile(artifact).use { archive ->
            archive.getInputStream(archive.getEntry("manifest.json")).use {
                ObjectMapper().readTree(it).required("pluginClassName").asText()
            }
        }
        // The JVM uses the corresponding debug classes. The class name and
        // registration path come from the real, packaged extension manifest.
        val plugin = Class.forName(entryPoint).asSubclass(BasePlugin::class.java)
            .getDeclaredConstructor().newInstance()
        plugin.filename = artifact.absolutePath
        if (plugin is Plugin) plugin.load(ContextWrapper(null)) else plugin.load()
        APIHolder.allProviders.withLock {
            APIHolder.allProviders.filter { it.sourcePlugin == artifact.absolutePath }.toList()
        }.also { require(it.isNotEmpty()) { "${artifact.name} registered no providers." } }
    }

    fun fromPackage(): List<MainAPI> = providers
}
