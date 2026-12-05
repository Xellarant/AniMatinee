import com.android.build.api.dsl.LibraryExtension
import com.lagradost.cloudstream3.gradle.CloudstreamExtension
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import java.util.Properties

buildscript {
    val pluginCommit = "32895aedb6366f5075cb99bbd2e6ce0a7cac325d"
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\..*") } }
    }
    dependencies {
        classpath("com.android.tools.build:gradle:8.7.3")
        classpath("com.android.tools:r8:9.1.57")
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.0")
        // JitPack published this commit with its 12-character revision.
        classpath("com.github.recloudstream:gradle:${pluginCommit.take(12)}")
    }
}

val apiLock = file("gradle/cloudstream-api.properties")
val apiCommit = Properties().apply { apiLock.inputStream().use { load(it) } }.getProperty("commit")
val sdkJar = gradle.gradleUserHomeDir.resolve("caches/animatinee-sdk/$apiCommit/classes.jar")
val prepareSdk = tasks.register<Exec>("prepareCloudStreamApi") {
    description = "Verify the cached API or produce it from the pinned upstream source."
    inputs.files(apiLock, file("scripts/prepare_sdk.py"))
    // Verify even on a cache hit. All subprojects share this task and cache.
    val python = if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"
    commandLine(python, file("scripts/prepare_sdk.py"), "--cache", sdkJar.parentFile.parentFile)
}

allprojects {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\..*") } }
    }
}

val ciVersion = providers.environmentVariable("PLUGIN_BUILD_VERSION").orNull?.let {
    it.toIntOrNull()?.takeIf { version -> version > 0 }
        ?: error("PLUGIN_BUILD_VERSION must be a positive integer.")
}

subprojects {
    apply(plugin = "com.android.library")
    apply(plugin = "kotlin-android")
    apply(plugin = "com.lagradost.cloudstream3.gradle")

    extensions.configure<CloudstreamExtension> {
        setRepo(providers.environmentVariable("GITHUB_REPOSITORY").orElse("Xellarant/AniMatinee").get())
    }
    extensions.configure<LibraryExtension> {
        namespace = "org.animatinee.plugins.${project.name.lowercase()}"
        compileSdk = 35
        buildToolsVersion = "35.0.0"
        defaultConfig {
            minSdk = 23
            targetSdk = 35
        }
        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_1_8
            targetCompatibility = JavaVersion.VERSION_1_8
        }
        testOptions.unitTests.isReturnDefaultValues = true
        sourceSets.getByName("test").java.srcDirs(
            rootProject.file("tests/contract/kotlin"), rootProject.file("tests/health/kotlin")
        )
    }
    tasks.withType<KotlinJvmCompile>().configureEach {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_1_8)
    }

    // The Gradle plugin's cloudstream(...) DSL otherwise downloads a rolling
    // pre-release. Supply the exact same stable classes to compiler and JVM tests.
    val hostApi = files(sdkJar).builtBy(prepareSdk)
    dependencies {
        add("compileOnly", hostApi)
        add("testImplementation", hostApi)
        add("testImplementation", "junit:junit:4.13.2")
        add("testImplementation", "com.fasterxml.jackson.core:jackson-databind:2.13.1")
        add("testRuntimeOnly", "com.fasterxml.jackson.module:jackson-module-kotlin:2.13.1")
        add("testImplementation", "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        add("testRuntimeOnly", "org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
        add("testImplementation", "org.jetbrains.kotlinx:atomicfu:0.33.0")
        add("testRuntimeOnly", "org.jetbrains.kotlinx:kotlinx-datetime:0.8.0")
        add("testRuntimeOnly", "io.ktor:ktor-http:3.5.0")
        add("testRuntimeOnly", "com.github.Blatzar:NiceHttp:0.4.18")
    }
    tasks.withType<Test>().configureEach {
        dependsOn("writeCacheEntry")
        val artifact = layout.buildDirectory.file("${project.name}.cs3")
        val entry = layout.buildDirectory.file("plugin-entry.json")
        inputs.files(artifact, entry)
        systemProperty("animatinee.artifact", artifact.get().asFile.absolutePath)
        systemProperty("animatinee.entry", entry.get().asFile.absolutePath)
    }
    afterEvaluate {
        ciVersion?.let { version = it }
        require(version.toString().toIntOrNull()?.let { it > 0 } == true) {
            "$name must have a positive integer plugin version."
        }
        val metadata = extensions.getByType<CloudstreamExtension>()
        require(!metadata.language.isNullOrBlank() && !metadata.tvTypes.isNullOrEmpty()) {
            "$name must declare CloudStream language and tvTypes."
        }
    }
}

// The upstream aggregate is registered by the first module. An empty repository
// still has a valid installable index and the same developer commands.
if (subprojects.isEmpty()) {
    tasks.register("testDebugUnitTest")
    tasks.register("make")
    tasks.register("makePluginsJson") {
        val index = layout.buildDirectory.file("plugins.json")
        outputs.file(index)
        doLast {
            index.get().asFile.apply {
                parentFile.mkdirs()
                writeText("[]\n")
            }
        }
    }
}
