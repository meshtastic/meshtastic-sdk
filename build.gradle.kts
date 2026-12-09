// build.gradle.kts — root

plugins {
    alias(libs.plugins.dokka)
    alias(libs.plugins.powerAssert) apply false
    alias(libs.plugins.kotlinSerialization) apply false
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.androidLibrary) apply false
    alias(libs.plugins.androidApplication) apply false
    alias(libs.plugins.androidKotlinMultiplatformLibrary) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.sqldelight) apply false
    alias(libs.plugins.spotless)
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.kover)
    // axionRelease applied conditionally below — it fails to apply when this build is
    // included as a Gradle composite build because the root project is not yet available.
    alias(libs.plugins.axionRelease) apply false
}

// Only configure SCM versioning when running as a standalone build. When included as a
// composite build (gradle.parent != null), version management is unnecessary and the plugin
// errors out trying to reach the root project too early.
if (gradle.parent == null) {
    apply(plugin = "pl.allegro.tech.build.axion-release")
    configure<pl.allegro.tech.build.axion.release.domain.VersionConfig> {
        tag {
            prefix.set("v")
        }
        versionIncrementer("incrementPatch")
    }
}

val resolvedVersion: String = if (gradle.parent == null) {
    extensions.getByType<pl.allegro.tech.build.axion.release.domain.VersionConfig>().version
} else {
    "0.0.0-composite"
}

allprojects {
    group = "org.meshtastic"
    version = resolvedVersion
}

val catalog = extensions
    .getByType<org.gradle.api.artifacts.VersionCatalogsExtension>()
    .named("libs")
val ktlintVersion = catalog.findVersion("ktlint").get().requiredVersion

spotless {
    val excludes = arrayOf(
        "**/build/**",
        "**/.gradle/**",
        "**/generated/**",
        "**/node_modules/**",
        "**/detekt-baseline.xml",
        "**/api/*.api",
        "gradle/wrapper/**",
        "**/*.iml",
        ".idea/**",
        // Local tooling directories, not sources. `.direnv/` holds nix-direnv's
        // flake inputs, which are read-only /nix/store paths — spotless copying
        // them into build/spotless-clean fails the task outright with
        // AccessDeniedException, so `./gradlew check` cannot run at all in a
        // Nix/direnv checkout. `.claude/` holds git worktrees, which drag in a
        // second copy of the tree (and its own .direnv).
        ".direnv/**",
        ".claude/**",
        "kotlin-js-store/**",
    )

    // Excludes go into the tree so the walk prunes them; targetExclude only subtracts after a full walk.
    fun sources(vararg patterns: String) = fileTree(rootDir) {
        include(*patterns)
        exclude(*excludes)
    }

    kotlin {
        target(sources("**/*.kt"))
        ktlint(ktlintVersion).editorConfigOverride(
            mapOf(
                "ktlint_function_naming_ignore_when_annotated_with" to "Composable",
            ),
        )
        licenseHeaderFile("config/spotless/license-header.txt")
    }
    kotlinGradle {
        target(sources("**/*.gradle.kts"))
        ktlint(ktlintVersion)
    }
    format("misc") {
        target(
            sources(
                "**/*.md",
                "**/*.yml",
                "**/*.yaml",
                "**/*.json",
                "**/*.toml",
                ".gitignore",
                ".gitattributes",
                ".editorconfig",
            ),
        )
        trimTrailingWhitespace()
        endWithNewline()
    }
}

subprojects {
    apply(plugin = "dev.detekt")

    val subCatalog = rootProject.extensions
        .getByType<org.gradle.api.artifacts.VersionCatalogsExtension>()
        .named("libs")
    val detektVersion = subCatalog.findVersion("detekt").get().requiredVersion
    val detektComposeRules = subCatalog.findLibrary("detektComposeRules").get()

    extensions.configure<dev.detekt.gradle.extensions.DetektExtension> {
        toolVersion = detektVersion
        // detekt's default source is src/{main,test}, which KMP modules lack; lint every source set.
        source.setFrom(files("src"))
        buildUponDefaultConfig = true
        config.setFrom(rootProject.files("config/detekt/detekt.yml"))
        baseline = file("detekt-baseline.xml")
        ignoreFailures = false
    }

    dependencies.add("detektPlugins", detektComposeRules)
}

// Every module on meshtastic.kmp.library; the dokka and kover aggregation list.
val libraryModules =
    setOf(
        "core",
        "transport-ble",
        "transport-tcp",
        "transport-serial",
        "transport-websocket",
        "firmware-update",
        "storage-sqldelight",
        "testing",
    )
dependencies {
    libraryModules.forEach {
        dokka(project(":$it"))
        kover(project(":$it"))
    }
}

tasks.named("check") {
    dependsOn(gradle.includedBuild("build-logic").task(":convention:test"))
}
