// firmware-update/build.gradle.kts
//
// Firmware update engine (ESP32 BLE and WiFi OTA, Nordic Legacy DFU) over a Kable BLE link.
// It is not a RadioTransport. Targets: Android, JVM, iOS, JS and Wasm; the WiFi OTA path and
// anything else with no web platform API lives in nonWebMain.

plugins {
    id("meshtastic.kmp.library")
    id("meshtastic.android.library")
    id("meshtastic.publishing")
    id("meshtastic.js.library")
    id("meshtastic.ios.framework")
    alias(libs.plugins.kotlinSerialization)
}

kotlin {
    // The engine's tests drive virtual time with runTest and TestScope.
    targets.configureEach {
        compilations.configureEach {
            if (name != "main") {
                compileTaskProvider.configure {
                    compilerOptions.optIn.add("kotlinx.coroutines.ExperimentalCoroutinesApi")
                }
            }
        }
    }

    // The default hierarchy template has webMain but no nonWebMain.
    applyDefaultHierarchyTemplate {
        common {
            group("nonWeb") {
                // A compilation predicate: withAndroidTarget() drops androidMain under
                // com.android.kotlin.multiplatform.library (KT-80409). "native" is nested so
                // iosMain itself, not only the leaf compilations, sees nonWebMain.
                withCompilations { it.platformType.name !in setOf("js", "wasm") }
                group("native")
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":core"))
            implementation(project(":transport-ble"))
            implementation(libs.kotlinxSerializationJson)
        }
        commonTest.dependencies { implementation(project(":testing")) }
        // Wi-Fi OTA opens a TCP socket and listens for a UDP broadcast, which a browser cannot; the Kable link
        // scans and connects directly. KableLinkSetup exposes Kable's builder types, so Kable is api here.
        getByName("nonWebMain").dependencies {
            implementation(libs.ktorNetwork)
            api(libs.kable)
        }
    }
}
