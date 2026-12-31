import java.util.Properties

plugins {
    alias(libs.plugins.melodix.android.application)
    alias(libs.plugins.melodix.android.compose)
    alias(libs.plugins.melodix.hilt)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.baselineprofile)
}

// ---------------------------------------------------------------------------
// Release signing. Two ways to give the key, never committed to git:
//  1. Local: signing/android.properties at the repo root, next to android/ (storeFile,
//     storePassword, keyAlias, keyPassword). The old app used the same file and key.
//     storeFile may be absolute or relative to the repo root.
//  2. CI: environment variables MELODIX_KEYSTORE_FILE, MELODIX_KEYSTORE_PASSWORD,
//     MELODIX_KEY_ALIAS, MELODIX_KEY_PASSWORD.
// Without either, the release APK is built unsigned.
// ---------------------------------------------------------------------------
data class SigningKey(val storeFile: File, val storePassword: String, val alias: String, val keyPassword: String)

val releaseKey: SigningKey? = run {
    val repoRoot = rootProject.projectDir.parentFile
    val propsFile = repoRoot.resolve("signing/android.properties")
    if (propsFile.exists()) {
        val p = Properties().apply { propsFile.inputStream().use { load(it) } }
        SigningKey(
            storeFile = repoRoot.resolve(p.getProperty("storeFile")),
            storePassword = p.getProperty("storePassword"),
            alias = p.getProperty("keyAlias"),
            keyPassword = p.getProperty("keyPassword"),
        )
    } else {
        System.getenv("MELODIX_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }?.let {
            SigningKey(
                storeFile = file(it),
                storePassword = System.getenv("MELODIX_KEYSTORE_PASSWORD").orEmpty(),
                alias = System.getenv("MELODIX_KEY_ALIAS").orEmpty(),
                keyPassword = System.getenv("MELODIX_KEY_PASSWORD").orEmpty(),
            )
        }
    }
}

android {
    namespace = "io.github.inoshmatheesha.melodix"

    defaultConfig {
        // The same id as the old Melodix, so this app installs over it as an update
        // (same signing key, higher versionCode) and brings its data along (OldAppData).
        applicationId = "io.github.inoshmatheesha.melodix"
        versionCode = providers.gradleProperty("melodix.versionCode").get().toInt()
        versionName = providers.gradleProperty("melodix.versionName").get()
        resValue("string", "app_name", "Melodix")
        // "Continue with Google": on once Google knows this app (see README, "Signing in").
        buildConfigField("boolean", "GOOGLE_SIGN_IN", providers.gradleProperty("melodix.googleSignIn").getOrElse("false"))
    }

    signingConfigs {
        if (releaseKey != null) {
            create("release") {
                storeFile = releaseKey.storeFile
                storePassword = releaseKey.storePassword
                keyAlias = releaseKey.alias
                keyPassword = releaseKey.keyPassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            resValue("string", "app_name", "Melodix Dev")
        }
        release {
            // R8 (full mode) shrinks, optimises and obfuscates the code; resources are shrunk too.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        buildConfig = true
        resValues = true
    }

    packaging {
        resources.excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/*.version", "DebugProbesKt.bin")
    }
}

baselineProfile {
    // Profiles are generated on demand (see README) and committed, not on every build.
    automaticGenerationDuringBuild = false
    // Puts the startup classes first in the dex file for a faster cold start.
    dexLayoutOptimization = true
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.ui)
    implementation(projects.core.data)
    implementation(projects.core.player)
    implementation(projects.core.sources)

    implementation(projects.feature.home)
    implementation(projects.feature.search)
    implementation(projects.feature.player)
    implementation(projects.feature.library)
    implementation(projects.feature.wrapped)
    implementation(projects.feature.settings)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    // Started on first use (see MelodixApp), not at app start.
    implementation(libs.androidx.work.runtime)
    "baselineProfile"(projects.baselineprofile)

    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
