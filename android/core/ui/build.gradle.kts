// The Melodix look: theme (colours, type, shapes, spacing, motion) and shared components.
plugins {
    alias(libs.plugins.melodix.android.library)
    alias(libs.plugins.melodix.android.compose)
}

android {
    namespace = "io.github.inoshmatheesha.melodix.core.ui"
}

dependencies {
    // Exposed with api(): every screen module needs these alongside the theme.
    api(libs.androidx.compose.foundation)
    api(libs.androidx.compose.animation)
    api(libs.androidx.compose.material3)
    api(libs.androidx.compose.material.icons)
    api(libs.androidx.compose.ui.graphics)
    api(libs.haze)
    api(libs.haze.blur)
    // The song menu is opened with a Track.
    api(projects.core.model)
    implementation(libs.coil.compose)
    implementation(libs.androidx.core.ktx)
    // The page() helper for registering pages.
    implementation(libs.androidx.navigation.compose)
}
