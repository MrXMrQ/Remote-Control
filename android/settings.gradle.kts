pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "remote-control"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

include(":app")

// Every folder under core/ and feature/ with a build.gradle.kts is a module.
// Adding a module needs no change here.
listOf("core", "feature").forEach { group ->
    file(group).listFiles()
        ?.filter { File(it, "build.gradle.kts").isFile }
        ?.sortedBy { it.name }
        ?.forEach { include(":$group:${it.name}") }
}
