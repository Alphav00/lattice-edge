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
// `:tui` is a pure Kotlin/JVM terminal view of the Phi graph. It needs no Android SDK, so a
// `-PcoreOnly=true` build can still configure and test it.
include(":tui")
if (!providers.gradleProperty("coreOnly").map { it.toBoolean() }.getOrElse(false)) {
    include(":app")
    // Separate test module (:qa-harness) that instruments :app on a device; it holds no product code.
    include(":qa-harness")
}
