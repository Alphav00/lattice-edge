// Security pins for the build (plugin) classpath. AGP, KSP and Paparazzi pull these in
// transitively at versions with known advisories (11 Dependabot alerts on settings.gradle.kts).
// Plugins are applied with `apply false` below, so this root buildscript classpath is the plugin
// classpath every module inherits; a constraint here upgrades the transitive versions without
// adding new dependencies. The CI step "Check for known-vulnerable dependencies" guards it.
buildscript {
    dependencies {
        constraints {
            classpath("org.bouncycastle:bcprov-jdk18on:1.87") {
                because("GHSA alerts 6-10 (critical/high/medium): fixed in 1.80.2 / 1.85")
            }
            classpath("org.bouncycastle:bcpkix-jdk18on:1.87") {
                because("Alert 5 (medium): fixed in 1.84; aligned with bcprov 1.87")
            }
            classpath("org.bouncycastle:bcutil-jdk18on:1.87") {
                because("Keep Bouncy Castle modules aligned with bcprov/bcpkix 1.87")
            }
            classpath("com.google.guava:guava:33.8.0-jre") {
                because("Alert 11 (high): fixed in guava 33.7.2")
            }
            classpath("org.bitbucket.b_c:jose4j:0.9.7") {
                because("Alert 4 (high): fixed in jose4j 0.9.6")
            }
            classpath("org.jdom:jdom2:2.0.6.1") {
                because("Alert 3 (high): XXE fixed in jdom2 2.0.6.1")
            }
            classpath("org.apache.commons:commons-lang3:3.18.0") {
                because("Alert 2 (medium): fixed in commons-lang3 3.18.0")
            }
            classpath("org.apache.httpcomponents:httpclient:4.5.14") {
                because("Alert 1 (medium): fixed in httpclient 4.5.13")
            }
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.paparazzi) apply false
}

// The same floors for every configuration of every project. GitHub's dependency submission
// resolves all of them (ksp/annotation-processor classpaths, lint, kotlin compiler classpaths,
// unit-test and androidTest classpaths), not only the ones that ship in the APK. The rule only
// raises a version that is below its floor; a higher or dynamic (range/+) request is left alone,
// and the CI guard catches anything that still resolves below the fixed-in version.
val securityFloors = mapOf(
    "org.bouncycastle:bcprov-jdk18on" to "1.87", // alerts 6-10
    "org.bouncycastle:bcpkix-jdk18on" to "1.87", // alert 5 (fixed in 1.84)
    "org.bouncycastle:bcutil-jdk18on" to "1.87", // aligned with bcprov/bcpkix
    "com.google.guava:guava" to "33.7.2", // alert 11; -jre or -android, see below
    "org.bitbucket.b_c:jose4j" to "0.9.7", // alert 4
    "org.jdom:jdom2" to "2.0.6.1", // alert 3
    "org.apache.commons:commons-lang3" to "3.18.0", // alert 2
    "org.apache.httpcomponents:httpclient" to "4.5.14", // alert 1 (fixed in 4.5.13)
)

fun versionBelow(version: String, floor: String): Boolean {
    fun parts(v: String) = Regex("""\d+(\.\d+)*""").find(v)?.value?.split('.')?.map { it.toLong() }.orEmpty()
    val a = parts(version)
    val b = parts(floor)
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrElse(i) { 0L }
        val y = b.getOrElse(i) { 0L }
        if (x != y) return x < y
    }
    // Same numbers: a pre-release (33.7.2-rc1-jre, 3.18.0-M1, 0.9.6-SNAPSHOT) is still below.
    return Regex("""(?i)[.\-_+](alpha|beta|rc|cr|m|milestone|snapshot|preview|pre|ea|dev)\d*(?=$|[.\-_+])""").containsMatchIn(version)
}

allprojects {
    configurations.configureEach {
        // On-device classpaths of an Android app (release/debug/androidTest runtime and compile)
        // keep guava-android, which is what ships in the APK. Everything else (host-side unit
        // tests, Paparazzi/layoutlib, ksp/room-compiler, lint, kotlin compiler) is a JVM classpath
        // and gets guava-jre.
        val onDevice = pluginManager.hasPlugin("com.android.application") &&
            Regex("(Runtime|Compile)Classpath$").containsMatchIn(name) &&
            !name.contains("UnitTest") && !name.contains("ScreenshotTest")
        resolutionStrategy.eachDependency {
            val module = "${requested.group}:${requested.name}"
            val floor = securityFloors[module] ?: return@eachDependency
            val version = requested.version
            if (version.isNullOrBlank() || version.any { it in "[](),+" }) return@eachDependency
            if (!versionBelow(version, floor)) return@eachDependency
            val target = when {
                module != "com.google.guava:guava" -> floor
                version.endsWith("-android") || onDevice -> "$floor-android"
                else -> "$floor-jre"
            }
            useVersion(target)
            because("Security floor $floor for $module (Dependabot alerts 1-11)")
        }
    }
}
