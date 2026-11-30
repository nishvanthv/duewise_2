package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.AllInbox
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.NotificationPrefsState
import com.example.data.remote.GmailAccountDto
import com.example.ui.CloudAccountState
import com.example.ui.SourcePermissionsState
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.AmberAlertDim
import com.example.ui.theme.CoolAsh
import com.example.ui.theme.CoralOverdue
import com.example.ui.theme.ElectricLime
import com.example.ui.theme.ElectricLimeDim
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.LayeredCharcoal
import com.example.ui.theme.ObsidianInk
import com.example.ui.theme.PureMist
import com.example.ui.theme.SlateOnyx

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourcesBottomSheet(
    sources: SourcePermissionsState,
    cloud: CloudAccountState,
    onDismiss: () -> Unit,
    onOpenAccountSheet: () -> Unit,
    onRequestSmsPermission: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onRequestPostNotificationsPermission: () -> Unit,
    onLinkGmail: () -> Unit,
    onDisconnectGmail: (accountId: String, email: String, purgeItems: Boolean) -> Unit,
    onToggleAccountAllInbox: (accountId: String, enabled: Boolean) -> Unit,
    onUpdateNotificationPrefs: (NotificationPrefsState) -> Unit,
    onClearGmailError: () -> Unit,
    onOpenPasteText: () -> Unit,
    onScanNow: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var disconnectTarget by remember { mutableStateOf<GmailAccountDto?>(null) }
    var purgeItemsOnDisconnect by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LayeredCharcoal,
        contentColor = PureMist
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (cloud.isOnline) Icons.Outlined.CloudDone else Icons.Outlined.CloudOff,
                    contentDescription = null,
                    tint = if (cloud.isOnline) ElectricLime else AmberAlert,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.sources_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = PureMist
                )
            }

            Text(
                text = stringResource(R.string.sources_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = CoolAsh
            )

            // Cloud Account Status Card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SlateOnyx,
                border = BorderStroke(
                    1.dp,
                    if (cloud.isSignedIn) ElectricLime.copy(alpha = 0.4f) else HairlineBorder
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AccountCircle,
                        contentDescription = null,
                        tint = if (cloud.isSignedIn) ElectricLime else PureMist,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (cloud.isSignedIn) {
                                cloud.displayName?.takeIf { it.isNotBlank() } ?: cloud.userEmail.orEmpty()
                            } else {
                                "DueWise Cloud Account"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = PureMist,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (cloud.isSignedIn) {
                                cloud.userEmail.orEmpty()
                            } else {
                                "Sign in to connect multiple Gmail inboxes and enable automatic background sync"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = CoolAsh
                        )
                    }
                    TextButton(
                        onClick = onOpenAccountSheet,
                        modifier = Modifier.testTag("sources_account_button")
                    ) {
                        Text(
                            text = if (cloud.isSignedIn) "Manage" else stringResource(R.string.account_sign_in),
                            style = MaterialTheme.typography.labelLarge,
                            color = ElectricLime
                        )
                    }
                }
            }

            if (!sources.gmailError.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = AmberAlertDim,
                    border = BorderStroke(1.dp, AmberAlert.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = "Gmail sync notice",
                            tint = AmberAlert,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = sources.gmailError,
                            style = MaterialTheme.typography.bodyMedium,
                            color = PureMist,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = onClearGmailError,
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Dismiss error",
                                tint = AmberAlert,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            // Multi-Account Backend-Managed Gmail Section
            val connectedAccounts = cloud.gmailAccounts
            val hasLinkedGmail = connectedAccounts.isNotEmpty()
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SlateOnyx,
                border = BorderStroke(
                    1.dp,
                    if (hasLinkedGmail) ElectricLime.copy(alpha = 0.45f) else HairlineBorder
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Mail,
                                contentDescription = stringResource(R.string.gmail_source_title),
                                tint = if (hasLinkedGmail) ElectricLime else PureMist,
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.gmail_source_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = PureMist
                            )
                            Text(
                                text = if (hasLinkedGmail) {
                                    "${connectedAccounts.size} Gmail inbox${if (connectedAccounts.size == 1) "" else "es"} connected"
                                } else {
                                    stringResource(R.string.gmail_source_desc)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = CoolAsh
                            )
                        }

                        if (sources.isGmailLinking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                color = ElectricLime,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = ElectricLimeDim,
                                modifier = Modifier
                                    .testTag("source_gmail_button")
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(onClick = onLinkGmail)
                            ) {
                                Text(
                                    text = if (hasLinkedGmail) {
                                        stringResource(R.string.link_another_gmail_action)
                                    } else {
                                        stringResource(R.string.link_gmail_action)
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = ElectricLime,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    if (hasLinkedGmail) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            connectedAccounts.forEach { account ->
                                val needsReauth = account.status == "REAUTH_REQUIRED" ||
                                    account.tokenStatus == "REVOKED"
                                val activeJob = cloud.recentSyncJobs.firstOrNull {
                                    it.gmailAccountId == account.id &&
                                        (it.status == "RUNNING" || it.status == "PENDING")
                                }

                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = LayeredCharcoal,
                                    border = BorderStroke(
                                        1.dp,
                                        if (needsReauth) AmberAlert.copy(alpha = 0.6f) else HairlineBorder
                                    )
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = if (needsReauth) {
                                                    Icons.Outlined.WarningAmber
                                                } else {
                                                    Icons.Outlined.CheckCircle
                                                },
                                                contentDescription = null,
                                                tint = if (needsReauth) AmberAlert else ElectricLime,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = account.gmailEmail,
                                                    style = MaterialTheme.typography.bodyMedium.copy(
                                                        fontWeight = FontWeight.Medium
                                                    ),
                                                    color = PureMist,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val statusLine = when {
                                                    activeJob != null ->
                                                        "Sync ${activeJob.status.lowercase()} (${activeJob.messagesProcessed} msgs, ${activeJob.itemsUpserted} items)"
                                                    needsReauth ->
                                                        account.lastErrorMessage ?: "Reconnection required"
                                                    !account.lastSyncCompletedAt.isNullOrBlank() ->
                                                        "Last sync: ${account.lastMessagesScanned} msgs · ${account.lastItemsUpserted} updates"
                                                    else -> "Connected · awaiting first sync"
                                                }
                                                Text(
                                                    text = statusLine,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (needsReauth) AmberAlert else CoolAsh,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (needsReauth) {
                                                TextButton(onClick = onLinkGmail) {
                                                    Text("Reconnect", color = AmberAlert)
                                                }
                                            }
                                            IconButton(
                                                onClick = {
                                                    purgeItemsOnDisconnect = false
                                                    disconnectTarget = account
                                                },
                                                modifier = Modifier.minimumInteractiveComponentSize()
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.PersonRemove,
                                                    contentDescription = "Disconnect ${account.gmailEmail}",
                                                    tint = CoolAsh,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.AllInbox,
                                                    contentDescription = null,
                                                    tint = if (account.allInboxScanEnabled) ElectricLime else CoolAsh,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Text(
                                                    text = stringResource(R.string.all_inbox_scanner_title),
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = CoolAsh
                                                )
                                            }
                                            Switch(
                                                checked = account.allInboxScanEnabled,
                                                onCheckedChange = { checked ->
                                                    onToggleAccountAllInbox(account.id, checked)
                                                },
                                                modifier = Modifier.testTag("all_inbox_switch_${account.id}"),
                                                colors = SwitchDefaults.colors(
                                                    checkedThumbColor = ObsidianInk,
                                                    checkedTrackColor = ElectricLime,
                                                    uncheckedThumbColor = CoolAsh,
                                                    uncheckedTrackColor = SlateOnyx
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Notification Preferences Card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SlateOnyx,
                border = BorderStroke(1.dp, HairlineBorder)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Notifications,
                            contentDescription = null,
                            tint = if (cloud.hasPostNotificationsPermission) ElectricLime else AmberAlert,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = stringResource(R.string.notifications_section_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = PureMist,
                            modifier = Modifier.weight(1f)
                        )
                        if (!cloud.hasPostNotificationsPermission) {
                            TextButton(
                                onClick = onRequestPostNotificationsPermission,
                                modifier = Modifier.testTag("enable_push_permission_button")
                            ) {
                                Text("Allow", color = ElectricLime)
                            }
                        }
                    }
                    if (!cloud.hasPostNotificationsPermission) {
                        Text(
                            text = stringResource(R.string.notifications_permission_needed),
                            style = MaterialTheme.typography.bodySmall,
                            color = AmberAlert
                        )
                    }
                    val prefs = cloud.notificationPrefs
                    NotificationToggleRow(
                        label = "New bills & subscriptions",
                        checked = prefs.notifyNewBills,
                        onCheckedChange = {
                            onUpdateNotificationPrefs(prefs.copy(notifyNewBills = it))
                        }
                    )
                    NotificationToggleRow(
                        label = "Upcoming due reminders",
                        checked = prefs.notifyDueReminders,
                        onCheckedChange = {
                            onUpdateNotificationPrefs(prefs.copy(notifyDueReminders = it))
                        }
                    )
                    NotificationToggleRow(
                        label = "Background sync updates",
                        checked = prefs.notifySyncUpdates,
                        onCheckedChange = {
                            onUpdateNotificationPrefs(prefs.copy(notifySyncUpdates = it))
                        }
                    )
                    NotificationToggleRow(
                        label = "Gmail reconnection alerts",
                        checked = prefs.notifyAuthAlerts,
                        onCheckedChange = {
                            onUpdateNotificationPrefs(prefs.copy(notifyAuthAlerts = it))
                        }
                    )
                }
            }

            // Preserved On-Device Sources
            SourceRowCard(
                icon = Icons.Outlined.Sms,
                title = stringResource(R.string.sms_source_title),
                subtitle = stringResource(R.string.sms_source_desc),
                isActive = sources.hasSmsPermission,
                actionLabel = if (sources.hasSmsPermission) {
                    stringResource(R.string.status_connected)
                } else {
                    stringResource(R.string.status_needed)
                },
                testTag = "source_sms_button",
                onAction = onRequestSmsPermission
            )

            SourceRowCard(
                icon = Icons.Outlined.NotificationsActive,
                title = stringResource(R.string.notification_source_title),
                subtitle = stringResource(R.string.notification_source_desc),
                isActive = sources.hasNotificationAccess,
                actionLabel = if (sources.hasNotificationAccess) {
                    stringResource(R.string.status_connected)
                } else {
                    stringResource(R.string.status_needed)
                },
                testTag = "source_notifications_button",
                onAction = onOpenNotificationAccess
            )

            SourceRowCard(
                icon = Icons.Outlined.ContentPaste,
                title = stringResource(R.string.paste_source_title),
                subtitle = stringResource(R.string.paste_source_desc),
                isActive = false,
                actionLabel = "Paste",
                testTag = "source_paste_button",
                onAction = onOpenPasteText
            )

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                onClick = {
                    onDismiss()
                    onScanNow()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("sources_scan_now_button"),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElectricLime,
                    contentColor = ObsidianInk
                )
            ) {
                Text(
                    text = stringResource(R.string.scan_now),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }

    disconnectTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { disconnectTarget = null },
            containerColor = LayeredCharcoal,
            titleContentColor = PureMist,
            textContentColor = CoolAsh,
            title = { Text("Disconnect ${target.gmailEmail}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("DueWise will revoke Google OAuth access and stop syncing this inbox.")
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { purgeItemsOnDisconnect = !purgeItemsOnDisconnect }
                    ) {
                        Checkbox(
                            checked = purgeItemsOnDisconnect,
                            onCheckedChange = { purgeItemsOnDisconnect = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = ElectricLime,
                                checkmarkColor = ObsidianInk
                            )
                        )
                        Text(
                            text = "Also remove synced bills from this inbox",
                            style = MaterialTheme.typography.bodyMedium,
                            color = PureMist
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val account = target
                        val purge = purgeItemsOnDisconnect
                        disconnectTarget = null
                        onDisconnectGmail(account.id, account.gmailEmail, purge)
                    }
                ) {
                    Text("Disconnect", color = CoralOverdue, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { disconnectTarget = null }) {
                    Text(stringResource(R.string.action_cancel), color = PureMist)
                }
            }
        )
    }
}

@Composable
private fun NotificationToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = CoolAsh
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ObsidianInk,
                checkedTrackColor = ElectricLime,
                uncheckedThumbColor = CoolAsh,
                uncheckedTrackColor = LayeredCharcoal
            )
        )
    }
}

@Composable
private fun SourceRowCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isActive: Boolean,
    actionLabel: String,
    testTag: String,
    onAction: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SlateOnyx,
        border = BorderStroke(1.dp, if (isActive) ElectricLime.copy(alpha = 0.4f) else HairlineBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = if (isActive) ElectricLime else PureMist,
                    modifier = Modifier.size(22.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = PureMist
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = CoolAsh
                )
            }

            if (isActive) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = ElectricLimeDim,
                    modifier = Modifier
                        .testTag(testTag)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onAction)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = ElectricLime,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = actionLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = ElectricLime
                        )
                    }
                }
            } else {
                TextButton(
                    onClick = onAction,
                    modifier = Modifier.testTag(testTag)
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = ElectricLime
                    )
                }
            }
        }
    }
}
