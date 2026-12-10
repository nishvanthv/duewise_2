package com.example.scanner

import android.content.Context
import android.content.MutableContextWrapper
import android.util.Base64
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.example.BuildConfig
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import java.security.SecureRandom

sealed class GoogleSignInOutcome {
    data class Success(
        val idToken: String,
        val nonce: String,
        val email: String,
        val displayName: String?
    ) : GoogleSignInOutcome()

    data object Cancelled : GoogleSignInOutcome()

    data class NotConfigured(val message: String) : GoogleSignInOutcome()

    data class Failed(val message: String) : GoogleSignInOutcome()
}

class GoogleSignInCoordinator(
    private val appContext: Context,
    private val webClientId: String = BuildConfig.GOOGLE_WEB_CLIENT_ID
) {
    private val credentialManager: CredentialManager by lazy {
        CredentialManager.create(appContext)
    }

    fun isConfigured(): Boolean = webClientId.trim().isNotEmpty()

    suspend fun signInWithGoogle(activityContext: Context): GoogleSignInOutcome {
        val cleanClientId = webClientId.trim()
        if (cleanClientId.isEmpty()) {
            return GoogleSignInOutcome.NotConfigured(
                "Google Sign-In is not configured yet. Set GOOGLE_WEB_CLIENT_ID in AI Studio Secrets (from your Google Cloud Web OAuth Client) and rebuild."
            )
        }

        val nonce = generateSecureRandomNonce()
        val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = cleanClientId)
            .setNonce(nonce)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()

        val mutableContext = MutableContextWrapper(activityContext)
        return try {
            val response = credentialManager.getCredential(
                context = mutableContext,
                request = request
            )
            parseCredentialResponse(response, nonce)
        } catch (_: GetCredentialCancellationException) {
            GoogleSignInOutcome.Cancelled
        } catch (_: NoCredentialException) {
            GoogleSignInOutcome.Failed(
                "No eligible Google account is available on this device, or the Android OAuth client SHA-1 fingerprint is not registered in Google Cloud Console."
            )
        } catch (ex: GetCredentialException) {
            GoogleSignInOutcome.Failed(
                ex.errorMessage?.toString()?.takeIf { it.isNotBlank() }
                    ?: "Google Sign-In failed. Check your Google Play Services and Google Cloud OAuth setup."
            )
        } catch (t: Throwable) {
            GoogleSignInOutcome.Failed(
                t.localizedMessage ?: "Unable to complete Google Sign-In."
            )
        }
    }

    suspend fun clearCredentialState() {
        runCatching {
            credentialManager.clearCredentialState(ClearCredentialStateRequest())
        }
    }

    companion object {
        fun generateSecureRandomNonce(byteLength: Int = 32): String {
            val randomBytes = ByteArray(byteLength)
            SecureRandom().nextBytes(randomBytes)
            return Base64.encodeToString(
                randomBytes,
                Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING
            )
        }

        fun parseCredentialResponse(
            response: GetCredentialResponse,
            nonce: String
        ): GoogleSignInOutcome {
            val credential = response.credential
            if (credential !is CustomCredential ||
                credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                return GoogleSignInOutcome.Failed("Received an unexpected credential type from Android Credential Manager.")
            }

            return try {
                val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(credential.data)
                val token = googleIdTokenCredential.idToken.trim()
                if (token.isEmpty()) {
                    GoogleSignInOutcome.Failed("Google returned an empty ID token.")
                } else {
                    GoogleSignInOutcome.Success(
                        idToken = token,
                        nonce = nonce,
                        email = googleIdTokenCredential.id,
                        displayName = googleIdTokenCredential.displayName
                    )
                }
            } catch (_: GoogleIdTokenParsingException) {
                GoogleSignInOutcome.Failed("Received an invalid Google ID token response.")
            }
        }
    }
}
