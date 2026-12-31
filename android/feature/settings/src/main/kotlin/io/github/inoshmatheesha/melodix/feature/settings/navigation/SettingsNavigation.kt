package io.github.inoshmatheesha.melodix.feature.settings.navigation

import androidx.navigation.NavGraphBuilder
import io.github.inoshmatheesha.melodix.core.ui.component.page
import io.github.inoshmatheesha.melodix.feature.settings.importer.ImportPage
import io.github.inoshmatheesha.melodix.feature.settings.update.UpdatesPage
import io.github.inoshmatheesha.melodix.feature.settings.account.AccountPage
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

/** Route of the account page (opened from Home's circle, Settings and Wrapped's invite). */
@Serializable
data object AccountRoute

/**
 * Settings and its sub-pages.
 * @param versionName the app version shown at the top (from the app's BuildConfig).
 */
fun NavGraphBuilder.settingsScreen(
    versionName: String,
    onOpenUpdates: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenAccount: () -> Unit,
    onBack: () -> Unit,
) {
    page<SettingsRoute> {
        SettingsPage(versionName = versionName, onOpenUpdates = onOpenUpdates, onOpenImport = onOpenImport, onOpenAccount = onOpenAccount)
    }
    page<AccountRoute> { AccountPage(onBack = onBack) }
    page<UpdatesRoute> { UpdatesPage(onBack = onBack) }
    page<ImportRoute> { ImportPage(onBack = onBack) }
}
