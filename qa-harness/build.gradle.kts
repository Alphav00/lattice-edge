plugins {
    // No version: the root build already puts AGP on the plugin classpath (`apply false` there).
    id("com.android.test")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.lattice.edge.qa"
    targetProjectPath = ":app"
    // Same platform as :app, so the test APK sees the app's own classes and resources.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        minSdk = 29
        targetSdk = 35
        testInstrumentationRunner = "com.lattice.edge.qa.LatticeTestRunner"
    }

    // The instrumentation runs inside the app's own process, and the platform refuses to start it when
    // the test APK carries another certificate than the app it targets
    // (ActivityManagerService.startInstrumentation compares the two signatures). So the harness signs
    // with the very same debug key as :app: LATTICE_KEYSTORE_* when it is set - CI decodes
    // ANDROID_DEBUG_KEYSTORE_B64 into it - and with the default debug keystore otherwise.
    signingConfigs {
        // A blank value counts as unset, so an empty export falls back to the default debug keystore.
        val ksPath = System.getenv("LATTICE_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
            ?: providers.gradleProperty("LATTICE_KEYSTORE_PATH").orNull?.takeIf { it.isNotBlank() }
        // Resolved exactly as :app resolves it (relative to app/), so both sign with the same file.
        val ksFile = ksPath?.let { project(":app").file(it) }
        if (ksPath != null && ksFile?.isFile != true) {
            throw GradleException(
                "LATTICE_KEYSTORE_PATH is set but $ksFile is not a file; the harness would be signed " +
                    "with another key than :app and am instrument would refuse it",
            )
        }
        if (ksFile != null) {
            getByName("debug") {
                storeFile = ksFile
                storePassword = System.getenv("LATTICE_KEYSTORE_PASS")
                    ?: providers.gradleProperty("LATTICE_KEYSTORE_PASS").orNull
                    ?: "android"
                keyAlias = System.getenv("LATTICE_KEY_ALIAS")
                    ?: providers.gradleProperty("LATTICE_KEY_ALIAS").orNull
                    ?: "androiddebugkey"
                keyPassword = System.getenv("LATTICE_KEY_PASS")
                    ?: providers.gradleProperty("LATTICE_KEY_PASS").orNull
                    ?: "android"
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // :app exposes :core as `implementation`, so the harness asks for it directly.
    implementation(project(":core"))
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.junit)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    // SettingsRepository's API mentions DataStore types, so the harness needs them to compile against it.
    implementation(libs.datastore.preferences)
}
