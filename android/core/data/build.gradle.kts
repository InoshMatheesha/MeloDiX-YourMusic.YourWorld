// Repositories (search, Home, play history, the library, downloads, local files), the
// Room database and the app's settings storage (DataStore).
plugins {
    alias(libs.plugins.melodix.android.library)
    alias(libs.plugins.melodix.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.inoshmatheesha.melodix.core.data"
}

dependencies {
    api(projects.core.model)
    api(projects.core.sources)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    // Downloads run as WorkManager jobs (they carry on when the app is closed).
    api(libs.androidx.work.runtime)
    implementation(libs.okhttp)
    implementation(libs.androidx.core.ktx)
    // "Continue with Google" (optional sign-in for syncing).
    implementation(libs.play.services.auth)
    ksp(libs.androidx.room.compiler)

    testImplementation(libs.okhttp.mockwebserver3)

    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}
