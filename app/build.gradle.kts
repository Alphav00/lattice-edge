plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.paparazzi)
}

android {
    namespace = "dev.lattice.edge"
    // Minor-API form (AGP 8.13+): AndroidX Compose 1.13 requires compiling against 37.1 or later.
    // DSL: https://developer.android.com/about/versions/16/qpr2/setup-sdk
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    sourceSets.getByName("androidTest").assets.srcDir("$projectDir/schemas")

    defaultConfig {
        applicationId = "dev.lattice.edge"
        minSdk = 31
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        targetSdk = 37
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
            ?: providers.gradleProperty("LATTICE_VERSION_CODE").orNull?.toIntOrNull()
            ?: 1
        versionName = "1.0.3"
        // arm64-v8a (Pixel 10) by default; add x86_64 for the emulator with -PwithX86=true (issue #66).
        ndk {
            abiFilters += "arm64-v8a"
            if (providers.gradleProperty("withX86").orNull?.toBoolean() == true) abiFilters += "x86_64"
        }
    }

    signingConfigs {
        val ksPath = System.getenv("LATTICE_KEYSTORE_PATH")
            ?: providers.gradleProperty("LATTICE_KEYSTORE_PATH").orNull
        val ksFile = ksPath?.let { file(it) }?.takeIf { it.isFile }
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

    // Release key (issue #32): set only where LATTICE_RELEASE_KEYSTORE_PATH points at a real file
    // (CI decodes ANDROID_RELEASE_KEYSTORE_B64; BLD uses gradle.properties outside the repo).
    // Without it, assembleRelease still builds an unsigned APK.
    val releaseKs = (System.getenv("LATTICE_RELEASE_KEYSTORE_PATH")
        ?: providers.gradleProperty("LATTICE_RELEASE_KEYSTORE_PATH").orNull)
        ?.let { file(it) }?.takeIf { it.isFile }
    if (releaseKs != null) {
        signingConfigs.create("release") {
            storeFile = releaseKs
            storePassword = System.getenv("LATTICE_RELEASE_KEYSTORE_PASS")
                ?: providers.gradleProperty("LATTICE_RELEASE_KEYSTORE_PASS").orNull
            keyAlias = System.getenv("LATTICE_RELEASE_KEY_ALIAS")
                ?: providers.gradleProperty("LATTICE_RELEASE_KEY_ALIAS").orNull
            keyPassword = System.getenv("LATTICE_RELEASE_KEY_PASS")
                ?: providers.gradleProperty("LATTICE_RELEASE_KEY_PASS").orNull
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            if (releaseKs != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    // liblattice_gguf.so: llama.cpp JNI bridge for GgufEngine (issue #31); ABIs come from defaultConfig.ndk.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    packaging {
        // Extract native libs to nativeLibraryDir so LiteRT-LM's NPU backend can find them.
        jniLibs { useLegacyPackaging = true }
    }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.glance.appwidget)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.room.testing)
    implementation(libs.datastore.preferences)
    implementation(libs.work.runtime.ktx)
    implementation(libs.tink.android)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.litertlm.android)
    implementation(libs.mlkit.genai.prompt)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    // guava-android arrives transitively on the release runtime classpath (it ships in the APK).
    // Dependabot alert 11: fixed in 33.7.2. CI step "Check for known-vulnerable dependencies".
    constraints {
        implementation("com.google.guava:guava:33.7.2-android") {
            because("Dependabot alert 11 (high): guava fixed in 33.7.2")
        }
        // Unit-test runtime only (Paparazzi/layoutlib); not in the APK. The CI guard checks
        // debugUnitTestRuntimeClasspath, which resolved these below the patched versions.
        testImplementation("org.bouncycastle:bcprov-jdk18on:1.85") {
            because("Dependabot alerts 6-10: bcprov fixed in 1.80.2 / 1.85")
        }
        testImplementation("org.bouncycastle:bcpkix-jdk18on:1.85") {
            because("Dependabot alert 5: bcpkix fixed in 1.84; aligned with bcprov 1.85")
        }
        testImplementation("org.bouncycastle:bcutil-jdk18on:1.85") {
            because("Keep Bouncy Castle modules aligned with bcprov/bcpkix 1.85")
        }
        testImplementation("org.apache.commons:commons-lang3:3.18.0") {
            because("Dependabot alert 2: commons-lang3 fixed in 3.18.0")
        }
        testImplementation("org.apache.httpcomponents:httpclient:4.5.14") {
            because("Dependabot alert 1: httpclient fixed in 4.5.13")
        }
    }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }
