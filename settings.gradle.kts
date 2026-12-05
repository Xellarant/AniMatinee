rootProject.name = "AniMatinee"

val modules = rootDir.resolve("plugins").listFiles().orEmpty()
    .filter { it.isDirectory && it.resolve("build.gradle.kts").isFile }
    .associateBy { it.name }
require(modules.keys.all { it.matches(Regex("[A-Za-z][A-Za-z0-9_]*")) }) {
    "Use letters, digits and underscores for plugin module names."
}

val selection = providers.gradleProperty("aniMatineeModules").orNull
val selected = when {
    selection == null -> modules.keys.sorted()
    selection.isEmpty() -> emptyList()
    else -> selection.split(',')
}
require(selected.distinct().size == selected.size && selected.all(modules::containsKey)) {
    "Unknown or repeated module in aniMatineeModules=$selection. Available: ${modules.keys.sorted()}"
}
for (name in selected) {
    include(":$name")
    project(":$name").projectDir = modules.getValue(name)
}
