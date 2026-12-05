package org.animatinee.fixture

import android.content.Context
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class SmokePlugin : Plugin() {
    override fun load(context: Context) = registerMainAPI(SmokeProvider())
}

class SmokeProvider : MainAPI() {
    override var name = "SmokeProvider"
    override var mainUrl = "https://fixture.invalid"
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Anime)
    override val hasMainPage = true
    override val mainPage = mainPageOf("fixture" to "Fixture")

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val title = newAnimeSearchResponse("Fixture episode", "$mainUrl/episode", fix = false)
        return newHomePageResponse(request, listOf(title), hasNext = false)
    }
}
