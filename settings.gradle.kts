pluginManagement {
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

rootProject.name = "lattice-edge"

// `:core` is pure Kotlin/JVM (router, OWUI client, tool schemas) and its tests run without an
// Android SDK. Pass -PcoreOnly=true to configure only that module (e.g. on a machine with no SDK).
include(":core")
if (!providers.gradleProperty("coreOnly").map { it.toBoolean() }.getOrElse(false)) {
    include(":app")
}
