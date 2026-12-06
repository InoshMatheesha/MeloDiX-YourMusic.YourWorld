plugins {
    alias(libs.plugins.melodix.android.feature)
}

android {
    namespace = "io.github.inoshmatheesha.melodix.feature.player"
}

dependencies {
    implementation(projects.core.player)
    // The heart in Now Playing and the queue.
    implementation(projects.core.data)
    // Loads the cover once more, small, to pick the glow colour of Now Playing.
    implementation(libs.coil.compose)
    implementation(libs.androidx.activity.compose)

    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
