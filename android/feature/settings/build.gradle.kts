plugins {
    alias(libs.plugins.melodix.android.feature)
}

android {
    namespace = "io.github.inoshmatheesha.melodix.feature.settings"
}

dependencies {
    // The settings, the updater, Clear cache and the import from the old app.
    implementation(projects.core.data)
    // Clear cache empties the cover cache through the image loader.
    implementation(libs.coil.compose)
    // Picking the export file.
    implementation(libs.androidx.activity.compose)
}
