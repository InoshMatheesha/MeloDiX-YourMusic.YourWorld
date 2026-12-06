package melodix.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.MinimalExternalModuleDependency
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.provider.Provider
import org.gradle.kotlin.dsl.getByType

/** SDK levels shared by every module. */
object MelodixSdk {
    /** Compile against Android 37.2 (Compose 1.13 needs at least 37.1). */
    const val COMPILE = 37
    const val COMPILE_MINOR = 2
    const val MIN = 26
    const val TARGET = 36
    val JAVA = JavaVersion.VERSION_17
}

/** The version catalog (gradle/libs.versions.toml). */
internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun VersionCatalog.lib(alias: String): Provider<MinimalExternalModuleDependency> =
    findLibrary(alias).orElseThrow { IllegalArgumentException("No library '$alias' in libs.versions.toml") }

internal fun VersionCatalog.pluginId(alias: String): String =
    findPlugin(alias).orElseThrow { IllegalArgumentException("No plugin '$alias' in libs.versions.toml") }
        .get().pluginId

/** Settings every app module gets. */
internal fun ApplicationExtension.applyMelodixDefaults() {
    compileSdk = MelodixSdk.COMPILE
    compileSdkMinor = MelodixSdk.COMPILE_MINOR
    defaultConfig {
        minSdk = MelodixSdk.MIN
        targetSdk = MelodixSdk.TARGET
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = MelodixSdk.JAVA
        targetCompatibility = MelodixSdk.JAVA
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

/** Settings every library module gets. */
internal fun LibraryExtension.applyMelodixDefaults() {
    compileSdk = MelodixSdk.COMPILE
    compileSdkMinor = MelodixSdk.COMPILE_MINOR
    defaultConfig {
        minSdk = MelodixSdk.MIN
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = MelodixSdk.JAVA
        targetCompatibility = MelodixSdk.JAVA
    }
    testOptions {
        targetSdk = MelodixSdk.TARGET
        unitTests.isReturnDefaultValues = true
    }
    lint { targetSdk = MelodixSdk.TARGET }
}
