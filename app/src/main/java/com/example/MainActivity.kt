package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.DueWiseScreen
import com.example.ui.DueWiseViewModel
import com.example.ui.theme.DueWiseTheme

class MainActivity : ComponentActivity() {

    private data class SharedEmailPayload(
        val text: String,
        val subject: String?
    )

    private var pendingSharedPayload by mutableStateOf<SharedEmailPayload?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extractSharePayload(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb())
        )
        setContent {
            DueWiseTheme {
                val viewModel: DueWiseViewModel = viewModel()
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val lifecycleOwner = LocalLifecycleOwner.current

                val smsPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { _ ->
                    viewModel.refreshSourcePermissions()
                }

                val notificationSettingsLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) {
                    viewModel.refreshSourcePermissions()
                }

                val accountPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    viewModel.onAccountPickedFromManager(
                        activity = this@MainActivity,
                        resultOk = result.resultCode == Activity.RESULT_OK,
                        data = result.data
                    )
                }

                val gmailAuthLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartIntentSenderForResult()
                ) { result ->
                    viewModel.onGmailResolutionResult(
                        activity = this@MainActivity,
                        resultOk = result.resultCode == Activity.RESULT_OK,
                        data = result.data
                    )
                }

                val gmailRecoverableLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    viewModel.onGmailRecoverableResult(
                        resultOk = result.resultCode == Activity.RESULT_OK
                    )
                }

                LaunchedEffect(pendingSharedPayload) {
                    val payload = pendingSharedPayload ?: return@LaunchedEffect
                    pendingSharedPayload = null
                    viewModel.onReceiveSharedText(
                        rawText = payload.text,
                        subject = payload.subject
                    )
                }

                LaunchedEffect(uiState.pendingAccountPickerIntent) {
                    val pickerIntent = uiState.pendingAccountPickerIntent ?: return@LaunchedEffect
                    viewModel.consumePendingAccountPickerIntent()
                    accountPickerLauncher.launch(pickerIntent)
                }

                LaunchedEffect(uiState.pendingGmailResolution) {
                    val pending = uiState.pendingGmailResolution ?: return@LaunchedEffect
                    viewModel.consumePendingGmailResolution()
                    gmailAuthLauncher.launch(
                        IntentSenderRequest.Builder(pending.intentSender).build()
                    )
                }

                LaunchedEffect(uiState.pendingGmailRecoverableIntent) {
                    val recoverableIntent = uiState.pendingGmailRecoverableIntent ?: return@LaunchedEffect
                    viewModel.consumePendingGmailRecoverableIntent()
                    gmailRecoverableLauncher.launch(recoverableIntent)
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
                    onScanNowClick = { viewModel.onScanNowClick(this@MainActivity) },
                    onLinkGmailClick = { viewModel.onLinkGmailClick(triggerScanAfter = true) },
                    onTabSelected = viewModel::onTabSelected,
                    onToggleShowCompleted = viewModel::onToggleShowCompleted,
                    onOpenSources = viewModel::openSourcesSheet,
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
                    onUnlinkGmailAccount = viewModel::onUnlinkGmailAccount,
                    onToggleAllInboxScanner = viewModel::onToggleAllInboxScanner,
                    onClearGmailError = viewModel::clearGmailError,
                    onExtractPastedText = viewModel::onScanPastedText
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharePayload(intent)
    }

    private fun extractSharePayload(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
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
