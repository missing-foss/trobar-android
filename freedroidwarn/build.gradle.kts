// SPDX-FileCopyrightText: 2026 missing-foss
//
// SPDX-License-Identifier: GPL-3.0-or-later

// FreeDroidWarn, vendored from upstream's V1.14 tag so the build needs no
// JitPack: see UPSTREAM.md. Only this build file is ours; src/ is upstream's,
// unchanged apart from the manifest (its package moved to `namespace` below,
// as current AGP requires).
plugins {
    id("com.android.library")
}

// Upstream's coordinates, so the app's SBOM names this module for what it is
// rather than `unspecified`. The version is read from UPSTREAM.md, the one
// place it is kept; a build fails if that line is missing.
group = "org.woheller69"
version = Regex("""^- \*\*Version:\*\* (\S+),""", RegexOption.MULTILINE)
    .find(file("UPSTREAM.md").readText())?.groupValues?.get(1)
    ?: throw GradleException("freedroidwarn/UPSTREAM.md has no '- **Version:** X,' line")

android {
    namespace = "org.woheller69.freeDroidWarn"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Locked like the app (CONTRIBUTING.md): freedroidwarn/gradle.lockfile.
dependencyLocking {
    lockAllConfigurations()
}

dependencies {
    // ContextCompat is all it uses; upstream pulls it in through appcompat.
    implementation("androidx.core:core-ktx:1.19.1")
}
