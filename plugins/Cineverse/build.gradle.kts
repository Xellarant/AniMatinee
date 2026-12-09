// SPDX-License-Identifier: GPL-3.0-or-later
version = 1

cloudstream {
    description = "Browse RetroCrush and Midnight Pulp titles. Playback is available through the publishers’ websites."
    authors = listOf("AniMatinee")
    status = 3
    language = "en"
    tvTypes = listOf("Anime", "AnimeMovie", "Movie", "TvSeries")
}

dependencies {
    compileOnly("com.squareup.okhttp3:okhttp:5.3.2")
    compileOnly("org.jsoup:jsoup:1.22.1")
    compileOnly("com.fasterxml.jackson.core:jackson-databind:2.13.1")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    testImplementation("org.jsoup:jsoup:1.22.1")
    testImplementation("com.squareup.okhttp3:okhttp:5.3.2")
}
