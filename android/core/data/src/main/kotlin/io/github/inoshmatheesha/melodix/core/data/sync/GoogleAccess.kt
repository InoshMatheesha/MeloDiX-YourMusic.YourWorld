package io.github.inoshmatheesha.melodix.core.data.sync

import android.accounts.Account
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The user closed Google's sign-in window. */
class SignInCancelled : Exception()

/** The key to the user's hidden Drive folder. */
interface GoogleAccess {
    /** Asks the user to choose an account and allow the folder; [ask] shows Google's window and returns its answer. */
    suspend fun signIn(ask: suspend (IntentSender) -> Intent?)

    /** From now on the keys are for [email]. */
    fun use(email: String?)

    /** A key that works now, without asking anything; null when the user has to sign in again. */
    suspend fun token(): String?

    /** Google refused [token]: don't offer it again. */
    suspend fun refused(token: String)
}

/** Whether this build can sign in at all, and where the Drive is. */
class CloudSetup(val enabled: Boolean, val api: String, val access: GoogleAccess)

/**
 * Google's own window on the phone (Google Play services). It keeps the sign-in; Melodix
 * never sees a password and stores no key.
 */
class PlayServicesAccess(private val context: Context) : GoogleAccess {

    private val client by lazy { Identity.getAuthorizationClient(context) }
    private val scope = Scope(DriveApi.SCOPE)
    @Volatile private var email: String? = null

    override fun use(email: String?) {
        this.email = email
    }

    override suspend fun signIn(ask: suspend (IntentSender) -> Intent?) {
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS) {
            throw SyncException(SyncProblem.NoPlayServices)
        }
        email = null
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(scope))
            .setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
            .build()
        var result = told { client.authorize(request).wait() }
        if (result.hasResolution()) {
            val answer = ask(result.pendingIntent!!.intentSender) ?: throw SignInCancelled()
            result = told { client.getAuthorizationResultFromIntent(answer) }
        }
        if (!allowed(result)) throw SyncException(SyncProblem.NotAllowed)
    }

    override suspend fun token(): String? {
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(scope))
        email?.takeIf { it.isNotEmpty() }?.let { request.setAccount(Account(it, "com.google")) }
        val result = told { client.authorize(request.build()).wait() }
        return result.accessToken.takeIf { !result.hasResolution() && allowed(result) }
    }

    override suspend fun refused(token: String) {
        runCatching { client.clearToken(ClearTokenRequest.builder().setToken(token).build()).wait() }
    }

    private fun allowed(result: AuthorizationResult) = result.accessToken != null && DriveApi.SCOPE in result.grantedScopes

    private inline fun <T> told(block: () -> T): T = try {
        block()
    } catch (e: ApiException) {
        throw when (e.statusCode) {
            CommonStatusCodes.CANCELED -> SignInCancelled()
            CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT -> SyncException(SyncProblem.Offline, e)
            CommonStatusCodes.SIGN_IN_REQUIRED -> SyncException(SyncProblem.SignInAgain, e)
            else -> SyncException(SyncProblem.Other, e)
        }
    }

    private suspend fun <T> Task<T>.wait(): T = suspendCancellableCoroutine { waiting ->
        addOnCompleteListener { task ->
            val error = task.exception
            if (error != null) waiting.resumeWithException(error) else waiting.resume(task.result)
        }
    }
}
