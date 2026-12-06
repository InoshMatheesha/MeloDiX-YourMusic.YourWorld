plugins {
    alias(libs.plugins.melodix.android.feature)
}

android {
    namespace = "io.github.inoshmatheesha.melodix.feature.home"
}

dependencies {
    implementation(projects.core.data)
    implementation(projects.core.player)
    // ReportDrawnWhen: tells Android (and the startup benchmark) when Home is usable.
    implementation(libs.androidx.activity.compose)
}
