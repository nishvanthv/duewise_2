package com.example.scanner

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed class GmailAuthOutcome {
    data class Authorized(val accessToken: String, val accountEmail: String) : GmailAuthOutcome()
    data class NeedsResolution(val pendingIntent: PendingIntent, val accountEmail: String) : GmailAuthOutcome()
    data class NeedsRecoverableIntent(val intent: Intent, val accountEmail: String) : GmailAuthOutcome()
    data class Failed(val message: String, val needsAndroidOAuthConfig: Boolean = false) : GmailAuthOutcome()
}

@Deprecated(
    message = "Replaced by backend-managed Gmail OAuth via GmailOAuthCoordinator and CloudSyncRepository.",
    level = DeprecationLevel.WARNING
)
class GmailAuthManager(private val appContext: Context) {

    private val gmailScope = "https://www.googleapis.com/auth/gmail.readonly"
    private val scopes = listOf(Scope(gmailScope))

    /**
     * Opens the native Android Google Account Manager chooser so the user can pick
     * any Google account on their device (or add a new one) to link for inbox scanning.
     */
    @Suppress("DEPRECATION")
    fun createAccountPickerIntent(): Intent {
        return AccountManager.newChooseAccountIntent(
            null,
            null,
            arrayOf("com.google"),
            null,
            null,
            null,
            null
        )
    }

    suspend fun authorizeAccount(
        email: String,
        activity: Activity? = null
    ): GmailAuthOutcome {
        val account = Account(email, "com.google")
        val client = if (activity != null) {
            Identity.getAuthorizationClient(activity)
        } else {
            Identity.getAuthorizationClient(appContext)
        }

        // First try Play Services AuthorizationClient scoped to the chosen Google account
        try {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(scopes)
                .setAccount(account)
                .build()

            val result = awaitTask(client.authorize(request))
            val pending = result.pendingIntent
            val token = result.accessToken
            when {
                result.hasResolution() && pending != null ->
                    return GmailAuthOutcome.NeedsResolution(pending, email)
                !token.isNullOrBlank() ->
                    return GmailAuthOutcome.Authorized(token, email)
            }
        } catch (apiEx: ApiException) {
            // Fall through to GoogleAuthUtil.getToken for per-account recovery consent
            val fallback = fetchTokenViaGoogleAuthUtil(email)
            if (fallback is GmailAuthOutcome.Authorized || fallback is GmailAuthOutcome.NeedsRecoverableIntent) {
                return fallback
            }
            val needsConfig = apiEx.statusCode == CommonStatusCodes.DEVELOPER_ERROR ||
                apiEx.statusCode == CommonStatusCodes.API_NOT_CONNECTED ||
                apiEx.statusCode == CommonStatusCodes.SIGN_IN_REQUIRED
            return GmailAuthOutcome.Failed(
                message = mapApiExceptionMessage(apiEx),
                needsAndroidOAuthConfig = needsConfig
            )
        } catch (_: Throwable) {
            // Fall through to GoogleAuthUtil.getToken
        }

        return fetchTokenViaGoogleAuthUtil(email)
    }

    suspend fun fetchTokenViaGoogleAuthUtil(email: String): GmailAuthOutcome =
        withContext(Dispatchers.IO) {
            try {
                val account = Account(email, "com.google")
                val token = GoogleAuthUtil.getToken(appContext, account, "oauth2:$gmailScope")
                if (token.isNotBlank()) {
                    GmailAuthOutcome.Authorized(token, email)
                } else {
                    GmailAuthOutcome.Failed(
                        message = "Could not obtain Gmail access token for $email.",
                        needsAndroidOAuthConfig = true
                    )
                }
            } catch (recoverable: UserRecoverableAuthException) {
                val recoveryIntent = recoverable.intent
                if (recoveryIntent != null) {
                    GmailAuthOutcome.NeedsRecoverableIntent(recoveryIntent, email)
                } else {
                    GmailAuthOutcome.Failed(
                        message = "Gmail permission requires approval for $email.",
                        needsAndroidOAuthConfig = true
                    )
                }
            } catch (t: Throwable) {
                GmailAuthOutcome.Failed(
                    message = t.localizedMessage ?: "Unable to access Gmail for $email.",
                    needsAndroidOAuthConfig = true
                )
            }
        }

    fun extractTokenFromIntent(activity: Activity?, data: Intent?): String? {
        if (data == null) return null
        val client = if (activity != null) {
            Identity.getAuthorizationClient(activity)
        } else {
            Identity.getAuthorizationClient(appContext)
        }
        return runCatching {
            val result: AuthorizationResult = client.getAuthorizationResultFromIntent(data)
            result.accessToken
        }.getOrNull()
    }

    private fun mapApiExceptionMessage(apiEx: ApiException): String {
        return when (apiEx.statusCode) {
            CommonStatusCodes.DEVELOPER_ERROR ->
                "Missing Android OAuth client in Google Cloud for this APK's SHA-1."
            CommonStatusCodes.SIGN_IN_REQUIRED ->
                "Google Sign-In required or APK SHA-1 is not registered in Google Cloud."
            CommonStatusCodes.NETWORK_ERROR ->
                "Network error while connecting to Google."
            else ->
                "Gmail linking failed (code ${apiEx.statusCode})."
        }
    }

    private suspend fun <T> awaitTask(task: com.google.android.gms.tasks.Task<T>): T {
        return suspendCancellableCoroutine { cont ->
            task.addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }.addOnFailureListener { exc ->
                if (cont.isActive) cont.resumeWithException(exc)
            }
        }
    }
}
