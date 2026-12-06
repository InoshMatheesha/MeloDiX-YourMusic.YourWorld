plugins {
    `kotlin-dsl`
}

group = "melodix.buildlogic"

dependencies {
    // Only the Android Gradle API: other plugins are applied by id.
    compileOnly(libs.android.gradle.api)
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "melodix.android.application"
            implementationClass = "melodix.buildlogic.AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "melodix.android.library"
            implementationClass = "melodix.buildlogic.AndroidLibraryConventionPlugin"
        }
        register("androidCompose") {
            id = "melodix.android.compose"
            implementationClass = "melodix.buildlogic.AndroidComposeConventionPlugin"
        }
        register("androidFeature") {
            id = "melodix.android.feature"
            implementationClass = "melodix.buildlogic.AndroidFeatureConventionPlugin"
        }
        register("hilt") {
            id = "melodix.hilt"
            implementationClass = "melodix.buildlogic.HiltConventionPlugin"
        }
    }
}
