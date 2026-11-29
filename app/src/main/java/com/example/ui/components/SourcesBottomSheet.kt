package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.material.icons.outlined.AllInbox
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.scanner.AppSignatureHelper
import com.example.ui.SourcePermissionsState
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.AmberAlertDim
import com.example.ui.theme.CoolAsh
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
    onDismiss: () -> Unit,
    onRequestSmsPermission: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onLinkGmail: () -> Unit,
    onUnlinkGmail: (String) -> Unit,
    onToggleAllInboxScanner: (Boolean) -> Unit,
    onClearGmailError: () -> Unit,
    onOpenPasteText: () -> Unit,
    onScanNow: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showSha1Details by remember { mutableStateOf(false) }
    var copiedSha1 by remember { mutableStateOf(false) }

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
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = ElectricLime,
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

            if (!sources.gmailError.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = AmberAlertDim,
                    border = BorderStroke(1.dp, AmberAlert.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ErrorOutline,
                                contentDescription = "Gmail connection notice",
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

                        if (sources.gmailNeedsSetupGuide) {
                            TextButton(onClick = { showSha1Details = !showSha1Details }) {
                                Text(
                                    text = if (showSha1Details) "Hide APK SHA-1 Details" else "View APK Package & SHA-1",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = ElectricLime
                                )
                            }
                        }

                        if (showSha1Details) {
                            val sha1 = remember(context) { AppSignatureHelper.getAppSha1(context) }
                            val pkg = remember(context) { context.packageName }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(end = 6.dp, bottom = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Pkg: $pkg",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                    color = PureMist
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "SHA-1: $sha1",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                        color = PureMist,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = {
                                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            cb?.setPrimaryClip(ClipData.newPlainText("DueWise SHA-1", sha1))
                                            copiedSha1 = true
                                        },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(
                                            imageVector = if (copiedSha1) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                            contentDescription = "Copy SHA-1",
                                            tint = ElectricLime,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            // Multi-Account Gmail + All-Inbox Scanner Card
            val hasLinkedGmail = sources.linkedGmailAccounts.isNotEmpty()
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
                                    "${sources.linkedGmailAccounts.size} Gmail account${if (sources.linkedGmailAccounts.size == 1) "" else "s"} linked"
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
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            sources.linkedGmailAccounts.forEach { email ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = LayeredCharcoal,
                                    border = BorderStroke(1.dp, HairlineBorder)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.CheckCircle,
                                            contentDescription = null,
                                            tint = ElectricLime,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = email,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = PureMist,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = { onUnlinkGmail(email) },
                                            modifier = Modifier.minimumInteractiveComponentSize()
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.PersonRemove,
                                                contentDescription = "Unlink $email",
                                                tint = CoolAsh,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // All-Inbox Scanner Toggle
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = LayeredCharcoal,
                        border = BorderStroke(1.dp, HairlineBorder)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AllInbox,
                                contentDescription = null,
                                tint = if (sources.allInboxScanEnabled) ElectricLime else CoolAsh,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.all_inbox_scanner_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = PureMist
                                )
                                Text(
                                    text = stringResource(R.string.all_inbox_scanner_desc),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = CoolAsh
                                )
                            }
                            Switch(
                                checked = sources.allInboxScanEnabled,
                                onCheckedChange = onToggleAllInboxScanner,
                                modifier = Modifier.testTag("all_inbox_scanner_switch"),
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
