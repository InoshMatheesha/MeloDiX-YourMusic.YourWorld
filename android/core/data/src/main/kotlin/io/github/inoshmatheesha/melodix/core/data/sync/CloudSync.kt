package io.github.inoshmatheesha.melodix.core.data.sync

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.ConnectivityManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.inoshmatheesha.melodix.core.data.db.MelodixDatabase
import io.github.inoshmatheesha.melodix.core.data.wrapped.ListeningStats
import io.github.inoshmatheesha.melodix.core.sources.link.PlaylistLinkSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** One device on the account page. [yearMs] is what was heard on it this year. */
data class DeviceLine(val id: String, val name: String, val kind: String, val here: Boolean, val lastSync: Long, val yearMs: Long)

/** Everything the account page, the circle on Home and the invite show. */
data class CloudStatus(
    /** This build can sign in. When false nothing about accounts is shown anywhere. */
    val available: Boolean = false,
    val account: SyncAccount? = null,
    val signingIn: Boolean = false,
    val syncing: Boolean = false,
    /** The first sync is bringing the devices together (or just did: then [report] is set). */
    val joining: Boolean = false,
    val report: JoinReport? = null,
    val problem: SyncProblem? = null,
    /** Another device deleted the synced data, so this one stopped syncing. */
    val gone: Boolean = false,
    val waitingForWifi: Boolean = false,
    val wifiOnly: Boolean = true,
    val lastSync: Long = 0,
    val devices: List<DeviceLine> = emptyList(),
    val showInvite: Boolean = false,
) {
    /** Only whether there can be an account and whose it is: the rest changes every few seconds while music plays. */
    fun who() = CloudStatus(available = available, account = account)
}

/**
 * The optional account: signing in with Google, and keeping this phone and the user's
 * other devices the same. Without signing in none of this does anything.
 */
@Singleton
class CloudSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val setup: CloudSetup,
    private val store: SyncStore,
    db: MelodixDatabase,
    stats: ListeningStats,
    client: OkHttpClient,
    links: PlaylistLinkSource,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val drive by lazy { DriveApi(client, setup.api, setup.access) }
    private val engine by lazy { SyncEngine(db, store, drive, ::thisDevice, links::find) }
    private val one = Mutex()

    private data class Doing(
        val signingIn: Boolean = false,
        val syncing: Boolean = false,
        val joining: Boolean = false,
        val report: JoinReport? = null,
        val problem: SyncProblem? = null,
        val gone: Boolean = false,
        val waiting: Boolean = false,
    )

    private val doing = MutableStateFlow(Doing())

    val status: StateFlow<CloudStatus> = combine(store.state.filterNotNull(), doing, stats.yearByDevice()) { s, d, year ->
        CloudStatus(
            available = setup.enabled,
            account = s.account,
            signingIn = d.signingIn,
            syncing = d.syncing,
            joining = d.joining,
            report = d.report,
            problem = d.problem,
            gone = d.gone && s.account == null,
            waitingForWifi = d.waiting && s.account != null,
            wifiOnly = s.wifiOnly,
            lastSync = s.lastSync,
            devices = thisDevice(s.deviceId).let { me -> listOf(DeviceLine(me.id, me.name, me.kind, true, s.lastSync, year[""] ?: 0)) } +
                s.seen.entries.sortedByDescending { it.value.at }.map { (id, d) -> DeviceLine(id, d.name, d.kind, false, d.at, year[id] ?: 0) },
            showInvite = setup.enabled && s.account == null && !s.inviteAnswered,
        )
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), CloudStatus())

    /** [CloudStatus.who], for what is on screen all the time: it changes only when someone signs in or out. */
    val who: Flow<CloudStatus> = status.map { it.who() }.distinctUntilChanged()

    init {
        if (setup.enabled) watch(db) else standAlone()
    }

    /**
     * Signing in was taken out of this build (melodix.googleSignIn=false). A phone that was
     * signed in is on its own again, as after "Sign out": the music stays, and Wrapped no
     * longer counts devices that can't be reached any more.
     */
    private fun standAlone() {
        scope.launch { one.withLock { if (store.get().account != null) leave() } }
    }

    /** Signed in: syncs shortly after the library changes, and now and then while music plays. */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    private fun watch(db: MelodixDatabase) {
        scope.launch {
            store.state.map { it?.account != null && it.joined }.distinctUntilChanged()
                .flatMapLatest { on -> if (on) changes(db) else emptyFlow() }
                .collect { auto() }
        }
    }

    @OptIn(FlowPreview::class)
    private fun changes(db: MelodixDatabase): Flow<Any> = merge(
        db.invalidationTracker.createFlow("liked", "playlists", "playlist_tracks", emitInitialState = false).debounce(CHANGE_WAIT_MS),
        db.invalidationTracker.createFlow("plays", emitInitialState = false).sample(PLAYS_WAIT_MS),
    )

    // ---------- signing in and out ----------

    /** "Continue with Google", then the first sync. [ask] shows Google's window. */
    fun signIn(ask: suspend (IntentSender) -> Intent?) {
        if (doing.value.signingIn || !setup.enabled) return
        doing.value = Doing(signingIn = true)
        scope.launch {
            one.withLock {
                try {
                    val before = store.get().account
                    setup.access.signIn(ask)
                    val account = drive.account()
                    // The same account again (Google wanted a new sign-in): carry on where it was.
                    if (before?.email != account.email) store.leave()
                    setup.access.use(account.email)
                    store.update { it.copy(account = account, inviteAnswered = true) }
                    doing.value = Doing(syncing = true, joining = !store.get().joined)
                    run()
                } catch (e: SignInCancelled) {
                    doing.value = Doing()
                } catch (e: SyncException) {
                    Log.w(TAG, "Sign-in: ${e.problem}", e)
                    doing.value = Doing(problem = e.problem)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Sign-in failed", e)
                    doing.value = Doing(problem = SyncProblem.Other)
                }
            }
        }
    }

    /** Leaves the account. The music stays, and Wrapped counts this phone only again. */
    fun signOut() {
        scope.launch { one.withLock { leave() } }
    }

    /** Deletes everything Melodix keeps in the user's Drive, then signs out. No device loses music. */
    fun deleteSyncedData() {
        scope.launch {
            one.withLock {
                doing.value = Doing(syncing = true)
                try {
                    for (file in drive.list()) drive.delete(file.id)
                    leave()
                } catch (e: SyncException) {
                    doing.value = Doing(problem = e.problem)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Deleting failed", e)
                    doing.value = Doing(problem = SyncProblem.Other)
                }
            }
        }
    }

    private suspend fun leave(gone: Boolean = false) {
        store.leave()
        engine.forgetOthers()
        setup.access.use(null)
        WorkManager.getInstance(context).run {
            cancelUniqueWork(WORK_NOW)
            cancelUniqueWork(WORK_DAILY)
        }
        doing.value = Doing(gone = gone)
    }

    // ---------- syncing ----------

    /** "Sync now": on any network. */
    fun syncNow() {
        scope.launch { sync(asked = true) }
    }

    /** Melodix came to the front: take in what the other devices did. */
    fun onOpen() {
        if (setup.enabled) scope.launch { auto() }
    }

    /** Melodix went to the back: hand over what was heard and changed, even if Android closes the app. */
    fun onLeave() {
        if (!setup.enabled) return
        scope.launch {
            val state = store.get()
            if (state.account != null && state.joined) SyncWorker.soon(context, state.wifiOnly)
        }
    }

    fun setWifiOnly(on: Boolean) {
        scope.launch {
            store.update { it.copy(wifiOnly = on) }
            SyncWorker.daily(context, on)
            auto()
        }
    }

    /** "Not now" on the invite: it isn't shown again. */
    fun answerInvite() {
        scope.launch { store.update { it.copy(inviteAnswered = true) } }
    }

    /** The first sync's result (or a problem) was read. */
    fun seen() {
        doing.value = doing.value.copy(joining = doing.value.syncing && doing.value.joining, report = null, problem = null, gone = false)
    }

    private suspend fun auto() = sync(asked = false)

    /** True when there is nothing left to do now (synced, or not signed in). */
    internal suspend fun sync(asked: Boolean): Boolean {
        val state = store.get()
        if (state.account == null || !setup.enabled) return true
        if (!asked && state.wifiOnly && !onWifi()) {
            doing.value = doing.value.copy(waiting = true)
            SyncWorker.soon(context, wifiOnly = true)
            return true
        }
        return one.withLock {
            if (store.get().account == null) return@withLock true
            setup.access.use(state.account.email)
            doing.value = Doing(syncing = true, joining = !state.joined, report = doing.value.report)
            run()
        }
    }

    private suspend fun run(): Boolean {
        val shown = doing.value
        try {
            val report = engine.sync()
            doing.value = Doing(joining = shown.joining || shown.report != null, report = report ?: shown.report)
            SyncWorker.daily(context, store.get().wifiOnly)
            return true
        } catch (e: SyncedDataGone) {
            leave(gone = true)
            return true
        } catch (e: SyncException) {
            Log.w(TAG, "Sync: ${e.problem}", e)
            doing.value = Doing(problem = e.problem)
            return e.problem != SyncProblem.Offline && e.problem != SyncProblem.Other
        } catch (e: CancellationException) {
            doing.value = Doing()
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Sync failed", e)
            doing.value = Doing(problem = SyncProblem.Other)
            return true
        }
    }

    private fun onWifi(): Boolean =
        context.getSystemService(ConnectivityManager::class.java)?.let { it.activeNetwork != null && !it.isActiveNetworkMetered } ?: false

    private fun thisDevice(id: String): SyncDevice {
        val given = runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
        val app = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        return SyncDevice(id, given?.takeIf { it.isNotBlank() } ?: Build.MODEL, SyncDevice.PHONE, app.orEmpty())
    }

    internal companion object {
        private const val TAG = "MelodixSync"
        private const val CHANGE_WAIT_MS = 20_000L
        private const val PLAYS_WAIT_MS = 30 * 60_000L
        const val WORK_NOW = "melodix-sync-soon"
        const val WORK_DAILY = "melodix-sync-daily"
    }
}

/** A sync while Melodix is closed or in the back. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val sync = EntryPointAccessors.fromApplication(applicationContext, SyncEntryPoint::class.java).cloudSync()
        return if (sync.sync(asked = false) || runAttemptCount >= 3) Result.success() else Result.retry()
    }

    /** How the worker (made by WorkManager, not Hilt) gets the app's [CloudSync]. */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SyncEntryPoint {
        fun cloudSync(): CloudSync
    }

    internal companion object {
        private fun needs(wifiOnly: Boolean) =
            Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build()

        /** As soon as the right network is there. */
        fun soon(context: Context, wifiOnly: Boolean) {
            val work = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(needs(wifiOnly)).build()
            WorkManager.getInstance(context).enqueueUniqueWork(CloudSync.WORK_NOW, ExistingWorkPolicy.KEEP, work)
        }

        fun daily(context: Context, wifiOnly: Boolean) {
            val work = PeriodicWorkRequestBuilder<SyncWorker>(12, TimeUnit.HOURS)
                .setInitialDelay(12, TimeUnit.HOURS).setConstraints(needs(wifiOnly)).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(CloudSync.WORK_DAILY, ExistingPeriodicWorkPolicy.UPDATE, work)
        }
    }
}
