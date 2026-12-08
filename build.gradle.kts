// Security pins for the build (plugin) classpath. AGP, KSP and Paparazzi pull these in
// transitively at versions with known advisories (11 Dependabot alerts on settings.gradle.kts).
// Plugins are applied with `apply false` below, so this root buildscript classpath is the plugin
// classpath every module inherits; a constraint here upgrades the transitive versions without
// adding new dependencies. The CI step "Check for known-vulnerable dependencies" guards it.
buildscript {
    dependencies {
        constraints {
            classpath("org.bouncycastle:bcprov-jdk18on:1.85") {
                because("GHSA alerts 6-10 (critical/high/medium): fixed in 1.80.2 / 1.85")
            }
            classpath("org.bouncycastle:bcpkix-jdk18on:1.85") {
                because("Alert 5 (medium): fixed in 1.84; aligned with bcprov 1.85")
            }
            classpath("org.bouncycastle:bcutil-jdk18on:1.85") {
                because("Keep Bouncy Castle modules aligned with bcprov/bcpkix 1.85")
            }
            classpath("com.google.guava:guava:33.7.2-jre") {
                because("Alert 11 (high): fixed in guava 33.7.2")
            }
            classpath("org.bitbucket.b_c:jose4j:0.9.6") {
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
