package com.example.scanner

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent

sealed class GmailOAuthCallbackResult {
    data class Connected(
        val accountId: String?,
        val email: String?
    ) : GmailOAuthCallbackResult()

    data class Failed(
        val reason: String
    ) : GmailOAuthCallbackResult()
}

object GmailOAuthCoordinator {
    const val CALLBACK_SCHEME = "duewise"
    const val CALLBACK_HOST = "oauth"
    const val CALLBACK_PATH = "/callback"
    const val REDIRECT_URI = "$CALLBACK_SCHEME://$CALLBACK_HOST$CALLBACK_PATH"

    fun launchAuthorizationBrowser(context: Context, authorizationUrl: String) {
        val uri = Uri.parse(authorizationUrl)
        val customTabsIntent = CustomTabsIntent.Builder()
            .setShowTitle(true)
            .build()
        customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY)

        runCatching {
            customTabsIntent.launchUrl(context, uri)
        }.onFailure {
            val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
            }
            context.startActivity(fallback)
        }
    }

    fun parseCallbackIntent(intent: Intent?): GmailOAuthCallbackResult? {
        val data = intent?.data ?: return null
        return parseCallbackUri(
            scheme = data.scheme,
            host = data.host,
            path = data.path,
            status = data.getQueryParameter("status"),
            accountId = data.getQueryParameter("accountId"),
            email = data.getQueryParameter("email"),
            reason = data.getQueryParameter("reason")
        )
    }

    fun parseCallbackUri(
        scheme: String?,
        host: String?,
        path: String?,
        status: String?,
        accountId: String?,
        email: String?,
        reason: String?
    ): GmailOAuthCallbackResult? {
        if (!scheme.equals(CALLBACK_SCHEME, ignoreCase = true) ||
            !host.equals(CALLBACK_HOST, ignoreCase = true) ||
            path != CALLBACK_PATH
        ) {
            return null
        }

        return when (status?.lowercase()) {
            "connected", "success" -> GmailOAuthCallbackResult.Connected(
                accountId = accountId?.takeIf { it.isNotBlank() },
                email = email?.takeIf { it.isNotBlank() }
            )
            else -> GmailOAuthCallbackResult.Failed(
                reason = mapFailureReason(reason)
            )
        }
    }

    private fun mapFailureReason(rawReason: String?): String {
        return when (rawReason?.lowercase()) {
            "access_denied" -> "Gmail authorization was cancelled before granting permission."
            "invalid_state", "expired_state" -> "Gmail connection session expired. Please try connecting again."
            "missing_refresh_token" -> "Google did not return offline access. Please reconnect and allow access."
            null, "" -> "Gmail authorization could not be completed."
            else -> "Gmail authorization failed: ${rawReason.replace('_', ' ')}"
        }
    }
}
