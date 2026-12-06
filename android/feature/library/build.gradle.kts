plugins {
    alias(libs.plugins.melodix.android.feature)
}

android {
    namespace = "io.github.inoshmatheesha.melodix.feature.library"
}

dependencies {
    implementation(projects.core.data)
    implementation(projects.core.player)
    implementation(libs.androidx.activity.compose)

    testImplementation(libs.kotlinx.coroutines.test)
}
