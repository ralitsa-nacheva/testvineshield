@file:OptIn(ExperimentalKotlinGradlePluginApi::class)

import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.jetbrains.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

kotlin {

    // -------------------------------------------------------------------------
    // Android target
    // -------------------------------------------------------------------------

    android {
        namespace = "com.rncoding.testvineshieldlibrary"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()

        // Enable Java compilation support.
        withJava()

        // Host/unit tests
        withHostTestBuilder {}

        // Instrumented/device tests
        withDeviceTestBuilder {
            sourceSetTreeName = "test"
        }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }

        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }

        androidResources {
            enable = true
        }
    }

    // -------------------------------------------------------------------------
    // iOS targets
    // -------------------------------------------------------------------------
    val iosTargets = listOf(
        iosArm64(),
        iosSimulatorArm64()
    )

    // Configure the generated iOS frameworks.
    iosTargets.forEach { target ->
        // Native test binaries also need MapLibre runtime system libraries (Xcode app flags are separate).
        target.binaries.all {
            linkerOpts("-lc++", "-lz", "-framework", "CoreFoundation", "-framework", "CoreGraphics",
                "-framework", "CoreText", "-framework", "Foundation", "-framework", "ImageIO",
                "-framework", "Metal", "-framework", "QuartzCore")
        }
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }
    // -------------------------------------------------------------------------
    // Room
    // -------------------------------------------------------------------------

    room {
        schemaDirectory("$projectDir/schemas")
    }

    // -------------------------------------------------------------------------
    // Source sets
    // -------------------------------------------------------------------------

    sourceSets {
        // Native SQLite integration tests use standard androidDeviceTest/iosTest directories.

        // =====================================================================
        // COMMON MAIN
        // =====================================================================

        commonMain.dependencies {
            implementation(libs.maplibre.compose)

            // Compose Multiplatform
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation(compose.components.resources)


            // Lifecycle
            implementation(libs.androidx.lifecycle.viewmodelCompose)
            implementation(libs.androidx.lifecycle.viewmodel)
            implementation(libs.androidx.lifecycle.runtime.compose)

            // Navigation
            implementation(libs.navigation3.ui)
            implementation(libs.lifecycle.viewmodel.navigation3)

            // Kotlin serialization
            implementation(libs.kotlinx.serialization.json)

            // Room
            implementation(libs.androidx.room.runtime)
            // P06H: promote exactly the graph already used by native qualification.
            implementation("io.github.pasichdev:sealite:1.0.1") { version { strictly("1.0.1") } }
            implementation("androidx.sqlite:sqlite:2.7.1") { version { strictly("2.7.1") } }
            implementation("androidx.sqlite:sqlite-bundled:2.7.1") { version { strictly("2.7.1") } }
            implementation("org.jetbrains.kotlinx:atomicfu:0.33.0") { version { strictly("0.33.0") } }
            implementation("org.jetbrains.kotlin:kotlin-stdlib:2.4.21") { version { strictly("2.4.21") } }

            // Koin
            implementation(libs.koin.compose)
            implementation(libs.koin.compose.viewmodel)
            api(libs.koin.core)

            // Ktor
            implementation(libs.bundles.ktor)

            // Coil
            implementation(libs.bundles.coil)

            // Date/time
            implementation(libs.kotlinx.datetime)

        }

        // =====================================================================
        // ANDROID MAIN
        // =====================================================================

        androidMain.dependencies {
            implementation(libs.androidx.appcompat)
            runtimeOnly(libs.maplibre.runtime)

            // Android Activity
            implementation(libs.androidx.activity.compose)


            // Koin
            implementation(libs.koin.android)
            implementation(libs.koin.androidx.compose)

            // Ktor Android engine
            implementation(libs.ktor.client.okhttp)

            // WorkManager
            implementation(libs.worker.runtime.ktx)

            // Biometric authentication
            implementation(libs.androidx.biometric)

            // Compose tooling
            implementation(libs.ui.tooling)
            implementation(libs.ui.tooling.preview)
        }

        // =====================================================================
        // NATIVE MAIN
        // =====================================================================

        nativeMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }

        // =====================================================================
        // COMMON TEST
        // =====================================================================

        commonTest.dependencies {
            implementation(libs.ktor.client.mock)
            implementation(libs.kotlin.test)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.kotlinx.coroutines.get()}")
        }

        val androidHostTest by getting {
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.kotlin.test.junit)
                implementation(libs.mockk)
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.kotlinx.coroutines.get()}")
            }
        }


        val androidDeviceTest by getting {
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.androidx.test.junit)
                implementation("androidx.test:runner:1.7.0")
                implementation("androidx.work:work-testing:2.11.1")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Common compiler options
    // -------------------------------------------------------------------------

    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
        optIn.add("kotlin.time.ExperimentalTime")
    }
}

// Qualification test sources stay opt-in. P06H production adapter uses the same pinned graph.
if (providers.gradleProperty("sealiteQualification").orNull == "true") {
    kotlin.sourceSets {
        fun org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet.qualifySealite() {
            kotlin.srcDir("src/encryptionQualification/kotlin")
            dependencies {
                implementation("io.github.pasichdev:sealite:1.0.1") { version { strictly("1.0.1") } }
                implementation("androidx.sqlite:sqlite:2.7.1") { version { strictly("2.7.1") } }
                implementation("androidx.sqlite:sqlite-bundled:2.7.1") { version { strictly("2.7.1") } }
                implementation("org.jetbrains.kotlinx:atomicfu:0.33.0") { version { strictly("0.33.0") } }
                implementation("org.jetbrains.kotlin:kotlin-stdlib:2.4.21") { version { strictly("2.4.21") } }
            }
        }
        getByName("androidDeviceTest").apply {
            qualifySealite()
            kotlin.srcDir("src/encryptionQualificationAndroidTest/kotlin")
        }
        getByName("iosTest").apply {
            qualifySealite()
            kotlin.srcDir("src/encryptionQualificationIosTest/kotlin")
        }
    }
}

// -----------------------------------------------------------------------------
// Room KSP
// -----------------------------------------------------------------------------
//
// KSP 2 requires processors to be attached explicitly to each target.
// Room needs to run for Android and all three iOS targets.
// -----------------------------------------------------------------------------

dependencies {
    add("kspAndroid", libs.androidx.room.compiler)
    add("kspIosArm64", libs.androidx.room.compiler)
    add("kspIosSimulatorArm64", libs.androidx.room.compiler)
}
compose.resources {
    packageOfResClass = "com.rncoding.testvineshield.resources"
}
