import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Lattice Runner: portable, node-based workflow graphs. Pure Kotlin/JVM so the same code runs in
// the app and as a jar on the PC or bld-golden. Design: project files plan/lattice-runner/design.md.
plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_17 }
}

application {
    mainClass.set("dev.lattice.edge.runner.RunnerCliKt")
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

// The sample graphs travel inside the module, so the app and the jar read the same files.
sourceSets.main { resources.srcDir("samples") }
