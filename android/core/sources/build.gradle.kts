// Music sources (YouTube Music, SoundCloud, ...) behind one MusicSource interface,
// plus the app's one shared OkHttp client.
plugins {
    alias(libs.plugins.melodix.android.library)
    alias(libs.plugins.melodix.hilt)
}

android {
    namespace = "io.github.inoshmatheesha.melodix.core.sources"
    defaultConfig {
        // Keep rules NewPipe Extractor and its JavaScript engine (Rhino) need under R8.
        consumerProguardFiles("consumer-rules.pro")
    }
}

dependencies {
    api(projects.core.model)
    api(libs.okhttp)
    implementation(libs.newpipe.extractor)
    implementation(libs.kotlinx.coroutines.android)
    // Reading Spotify's public playlist page (its data is JSON), no code generation needed.
    implementation(libs.kotlinx.serialization.json)
}

// LiveSourcesTest only runs with -Pmelodix.live=true (it needs the internet).
val live = providers.gradleProperty("melodix.live").getOrElse("false")
tasks.withType<Test>().configureEach {
    systemProperty("melodix.live", live)
    testLogging.showStandardStreams = live == "true"
}
