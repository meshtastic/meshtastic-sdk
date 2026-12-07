/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

        pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
            pluginManager.apply("com.android.kotlin.multiplatform.library")

            extensions.configure<KotlinMultiplatformExtension> {
                extensions.configure<KotlinMultiplatformAndroidLibraryExtension> {
                    namespace = "org.meshtastic.sdk.${project.name.replace("-", ".")}"
                    val compileSdkMinor = libs.findVersion("androidCompileSdkMinor").get().requiredVersion.toInt()
                    compileSdk {
                        version = release(libs.findVersion("androidCompileSdk").get().requiredVersion.toInt()) {
                            minorApiLevel = compileSdkMinor
                        }
                    }
                    minSdk = libs.findVersion("androidMinSdk").get().requiredVersion.toInt()
                    withHostTest {}
                    val consumerRules = project.file("consumer-rules.pro")
                    if (consumerRules.exists()) {
                        optimization.consumerKeepRules.apply {
                            publish = true
                            file(consumerRules)
                        }
                    }
                }
            }
        }
    }
}
