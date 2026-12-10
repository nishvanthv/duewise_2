package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.scanner.GmailOAuthCallbackResult
import com.example.scanner.GmailOAuthCoordinator
import com.example.scanner.GoogleSignInCoordinator
import com.example.ui.DueWiseScreen
import com.example.ui.DueWiseViewModel
import com.example.ui.theme.DueWiseTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private data class SharedEmailPayload(
        val text: String,
        val subject: String?
    )

    private var pendingSharedPayload by mutableStateOf<SharedEmailPayload?>(null)
    private var pendingOAuthCallback by mutableStateOf<GmailOAuthCallbackResult?>(null)
    private var pendingNotificationEvent by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb())
        )
        setContent {
            DueWiseTheme {
                val viewModel: DueWiseViewModel = viewModel()
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val lifecycleOwner = LocalLifecycleOwner.current
                val coroutineScope = rememberCoroutineScope()
                val googleSignInCoordinator = remember { GoogleSignInCoordinator(applicationContext) }

                val smsPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { _ ->
                    viewModel.refreshSourcePermissions()
                }

                val postNotificationsLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { _ ->
                    viewModel.refreshSourcePermissions()
                }

                val notificationSettingsLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) {
                    viewModel.refreshSourcePermissions()
                }

                LaunchedEffect(pendingSharedPayload) {
                    val payload = pendingSharedPayload ?: return@LaunchedEffect
                    pendingSharedPayload = null
                    viewModel.onReceiveSharedText(
                        rawText = payload.text,
                        subject = payload.subject
                    )
                }

                LaunchedEffect(pendingOAuthCallback) {
                    val callback = pendingOAuthCallback ?: return@LaunchedEffect
                    pendingOAuthCallback = null
                    viewModel.onGmailOAuthCallback(callback)
                }

                LaunchedEffect(pendingNotificationEvent) {
                    val eventType = pendingNotificationEvent ?: return@LaunchedEffect
                    pendingNotificationEvent = null
                    viewModel.onNotificationOpened(eventType)
                }

                LaunchedEffect(uiState.pendingOAuthBrowserUrl) {
                    val authUrl = uiState.pendingOAuthBrowserUrl ?: return@LaunchedEffect
                    viewModel.consumePendingOAuthBrowserUrl()
                    GmailOAuthCoordinator.launchAuthorizationBrowser(
                        context = this@MainActivity,
                        authorizationUrl = authUrl
                    )
                }

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            viewModel.refreshSourcePermissions()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                DueWiseScreen(
                    uiState = uiState,
                    onScanNowClick = viewModel::onScanNowClick,
                    onLinkGmailClick = viewModel::onLinkGmailClick,
                    onTabSelected = viewModel::onTabSelected,
                    onToggleShowCompleted = viewModel::onToggleShowCompleted,
                    onOpenSources = viewModel::openSourcesSheet,
                    onOpenAccount = viewModel::openAccountSheet,
                    onOpenAddManual = viewModel::openAddSheet,
                    onOpenDetail = viewModel::openDetailSheet,
                    onOpenEdit = viewModel::openEditSheet,
                    onOpenPasteText = { viewModel.openPasteTextSheet() },
                    onDismissSheet = viewModel::dismissSheet,
                    onDismissBanner = viewModel::dismissBanner,
                    onSaveManualItem = viewModel::onSaveManualItem,
                    onToggleCompleted = viewModel::onToggleCompleted,
                    onDeleteItem = viewModel::onDeleteItem,
                    onUndoLastAction = viewModel::onUndoLastAction,
                    onClearUndoItem = viewModel::clearUndoItem,
                    onRequestSmsPermission = {
                        smsPermissionLauncher.launch(Manifest.permission.READ_SMS)
                    },
                    onOpenNotificationAccess = {
                        notificationSettingsLauncher.launch(
                            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        )
                    },
                    onRequestPostNotificationsPermission = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            postNotificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onDisconnectGmailAccount = viewModel::onDisconnectGmailAccount,
                    onToggleAccountAllInbox = viewModel::onToggleAccountAllInbox,
                    onUpdateNotificationPrefs = viewModel::onUpdateNotificationPreferences,
                    onClearGmailError = viewModel::clearGmailError,
                    onExtractPastedText = viewModel::onScanPastedText,
                    onLogin = viewModel::onLoginClick,
                    onRegister = viewModel::onRegisterClick,
                    onSyncCloudNow = viewModel::onSyncCloudNowClick,
                    onLogout = viewModel::onLogoutClick,
                    onDeleteAccount = viewModel::onDeleteAccountClick,
                    onClearAuthError = viewModel::clearAuthError,
                    onGoogleSignIn = { currency ->
                        if (!uiState.cloud.isAuthBusy) {
                            viewModel.onGoogleSignInStarting()
                            coroutineScope.launch {
                                val outcome = googleSignInCoordinator.signInWithGoogle(this@MainActivity)
                                viewModel.onGoogleSignInOutcome(outcome, currency)
                            }
                        }
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val oauthCallback = GmailOAuthCoordinator.parseCallbackIntent(intent)
        if (oauthCallback != null) {
            pendingOAuthCallback = oauthCallback
            intent?.data = null
            return
        }

        val notificationEvent = intent?.getStringExtra("from_notification_event")?.trim()
        if (!notificationEvent.isNullOrBlank()) {
            pendingNotificationEvent = notificationEvent
            intent.removeExtra("from_notification_event")
            return
        }

        if (intent?.action == Intent.ACTION_SEND) {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
            val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()
            if (sharedText.isNotBlank() || !sharedSubject.isNullOrBlank()) {
                pendingSharedPayload = SharedEmailPayload(
                    text = sharedText,
                    subject = sharedSubject
                )
                intent.action = null
            }
        }
    }
}
