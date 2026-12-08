// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from Bnyro/GermanProviders, PlutoTV/build.gradle.kts at
// 2589f45f9cace1e01ac53d82a825a1a8d400b070.
version = 1

cloudstream {
    description = "Pluto TV on-demand films and series, with anime shelves first"
    authors = listOf("AniMatinee", "Bnyro")
    status = 3 // Beta while Google TV acceptance testing is in progress.
    language = "en"
    tvTypes = listOf("Anime", "AnimeMovie", "Movie", "TvSeries")
}

dependencies {
    // These libraries are already present in the CloudStream 4.8.0 host.
    compileOnly("com.squareup.okhttp3:okhttp:5.3.2")
    compileOnly("com.fasterxml.jackson.core:jackson-databind:2.13.1")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    testImplementation("com.squareup.okhttp3:okhttp:5.3.2")
}
