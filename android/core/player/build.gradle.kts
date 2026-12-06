// Playback: Media3 ExoPlayer inside a MediaSessionService (background play, notification,
// lock screen, Bluetooth and headset buttons), and PlayerConnection, the app's handle on it.
plugins {
    alias(libs.plugins.melodix.android.library)
    alias(libs.plugins.melodix.hilt)
}

android {
    namespace = "io.github.inoshmatheesha.melodix.core.player"
}

dependencies {
    api(projects.core.model)
    implementation(projects.core.sources)
    api(libs.media3.session)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.kotlinx.coroutines.android)
}
