plugins {
    alias(libs.plugins.melodix.android.feature)
}

android {
    namespace = "io.github.inoshmatheesha.melodix.feature.wrapped"
}

dependencies {
    implementation(projects.core.data)
    implementation(projects.core.player)
}
