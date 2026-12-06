pluginManagement {
    // Our convention plugins live in build-logic/.
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // NewPipe Extractor is published on JitPack only. Nothing else may come from there.
        maven("https://jitpack.io") {
            content { includeGroup("com.github.TeamNewPipe") }
        }
    }
}

rootProject.name = "Melodix"

// Lets build files write projects.core.ui instead of project(":core:ui").
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

include(":app")
include(":baselineprofile")

include(":core:model")
include(":core:ui")
include(":core:data")
include(":core:player")
include(":core:sources")

include(":feature:home")
include(":feature:search")
include(":feature:player")
include(":feature:library")
include(":feature:wrapped")
include(":feature:settings")
