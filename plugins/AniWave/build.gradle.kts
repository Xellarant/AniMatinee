// SPDX-License-Identifier: GPL-3.0-or-later
version = 1

cloudstream {
    description = "AniWave anime catalog, episode previews and guest playback on supported players"
    authors = listOf("AniMatinee")
    status = 3
    language = "en"
    tvTypes = listOf("Anime", "AnimeMovie", "OVA")
}

dependencies {
    compileOnly("com.squareup.okhttp3:okhttp:5.3.2")
    compileOnly("org.jsoup:jsoup:1.22.1")
    compileOnly("com.fasterxml.jackson.core:jackson-databind:2.13.1")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    testImplementation("com.squareup.okhttp3:okhttp:5.3.2")
    testImplementation("org.jsoup:jsoup:1.22.1")
}

tasks.withType<Test>().configureEach {
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
}
