package io.github.inoshmatheesha.melodix.feature.settings.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import io.github.inoshmatheesha.melodix.feature.settings.importer.ImportPage
import io.github.inoshmatheesha.melodix.feature.settings.update.UpdatesPage
import kotlinx.serialization.Serializable
import io.github.inoshmatheesha.melodix.feature.settings.SettingsRoute as SettingsPage

/** Route of the Settings screen. */
@Serializable
data object SettingsRoute

/** Route of the Updates page (opened from Settings). */
@Serializable
data object UpdatesRoute

/** Route of the "Import from Melodix" page (opened from Settings). */
@Serializable
data object ImportRoute

/**
 * Settings and its two sub-pages.
 * @param versionName the app version shown at the top (from the app's BuildConfig).
 */
fun NavGraphBuilder.settingsScreen(
    versionName: String,
    onOpenUpdates: () -> Unit,
    onOpenImport: () -> Unit,
    onBack: () -> Unit,
) {
    composable<SettingsRoute> {
        SettingsPage(versionName = versionName, onOpenUpdates = onOpenUpdates, onOpenImport = onOpenImport)
    }
    composable<UpdatesRoute> { UpdatesPage(onBack = onBack) }
    composable<ImportRoute> { ImportPage(onBack = onBack) }
}
