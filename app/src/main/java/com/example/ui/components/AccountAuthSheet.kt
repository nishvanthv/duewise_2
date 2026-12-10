package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Logout
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.CloudAccountState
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
fun AccountAuthSheet(
    cloud: CloudAccountState,
    defaultCurrency: String,
    onDismiss: () -> Unit,
    onLogin: (email: String, password: String) -> Unit,
    onRegister: (email: String, password: String, displayName: String?, currency: String) -> Unit,
    onSyncNow: () -> Unit,
    onLogout: () -> Unit,
    onDeleteAccount: () -> Unit,
    onClearError: () -> Unit,
    onGoogleSignIn: (currency: String) -> Unit = {}
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var isCreateAccount by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf(defaultCurrency) }
    var localError by remember { mutableStateOf<String?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.AccountCircle,
                    contentDescription = null,
                    tint = ElectricLime,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = if (cloud.isSignedIn) "DueWise Cloud Account" else "DueWise Cloud Sign In",
                    style = MaterialTheme.typography.headlineMedium,
                    color = PureMist
                )
            }

            val displayedError = localError ?: cloud.authError
            if (!displayedError.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AmberAlertDim,
                    border = BorderStroke(1.dp, AmberAlert.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = AmberAlert,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = displayedError,
                            style = MaterialTheme.typography.bodyMedium,
                            color = PureMist,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (cloud.isSignedIn) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = SlateOnyx,
                    border = BorderStroke(1.dp, HairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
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
                                text = cloud.displayName?.takeIf { it.isNotBlank() } ?: "DueWise Member",
                                style = MaterialTheme.typography.titleMedium,
                                color = PureMist
                            )
                        }
                        Text(
                            text = cloud.userEmail.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = CoolAsh
                        )
                        Text(
                            text = when {
                                !cloud.isOnline -> "Offline — cached cloud items available (${cloud.pendingSyncCount} pending sync)"
                                cloud.pendingSyncCount > 0 -> "${cloud.pendingSyncCount} offline change(s) waiting to sync"
                                !cloud.lastCloudSyncIso.isNullOrBlank() -> "Cloud sync active · ${cloud.gmailAccounts.size} Gmail inbox(es)"
                                else -> "Connected to DueWise Cloud"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (cloud.isOnline) ElectricLime else AmberAlert
                        )
                    }
                }

                Button(
                    onClick = onSyncNow,
                    enabled = !cloud.isAuthBusy && cloud.isOnline,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("account_sync_now_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ElectricLime,
                        contentColor = ObsidianInk
                    )
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Sync,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 6.dp)
                    )
                    Text(
                        text = "Sync Cloud Records Now",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }

                OutlinedButton(
                    onClick = onLogout,
                    enabled = !cloud.isAuthBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("account_logout_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HairlineBorder)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Logout,
                        contentDescription = null,
                        tint = PureMist,
                        modifier = Modifier.padding(end = 6.dp)
                    )
                    Text(stringResource(R.string.account_logout), color = PureMist)
                }

                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    enabled = !cloud.isAuthBusy && cloud.isOnline,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("account_delete_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, CoralOverdue.copy(alpha = 0.55f))
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteForever,
                        contentDescription = null,
                        tint = CoralOverdue,
                        modifier = Modifier.padding(end = 6.dp)
                    )
                    Text(stringResource(R.string.account_delete), color = CoralOverdue)
                }
            } else {
                Text(
                    text = "Sign in to connect Gmail inboxes, sync bills automatically in the background, and receive payment reminders.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = CoolAsh
                )

                OutlinedButton(
                    onClick = {
                        localError = null
                        onClearError()
                        onGoogleSignIn(currency)
                    },
                    enabled = !cloud.isAuthBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("auth_google_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HairlineBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = SlateOnyx,
                        contentColor = PureMist
                    )
                ) {
                    if (cloud.isAuthBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = ElectricLime,
                            strokeWidth = 2.dp
                        )
                    } else {
                        GoogleGMark(modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(10.dp))
                        Text(
                            text = stringResource(R.string.account_continue_google),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = PureMist
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider(
                        modifier = Modifier.weight(1f),
                        thickness = 1.dp,
                        color = HairlineBorder
                    )
                    Text(
                        text = stringResource(R.string.account_or_email),
                        style = MaterialTheme.typography.labelSmall,
                        color = CoolAsh
                    )
                    HorizontalDivider(
                        modifier = Modifier.weight(1f),
                        thickness = 1.dp,
                        color = HairlineBorder
                    )
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = SlateOnyx,
                    border = BorderStroke(1.dp, HairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        AuthModeTab(
                            label = stringResource(R.string.account_sign_in),
                            selected = !isCreateAccount,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("auth_mode_login_tab"),
                            onClick = {
                                isCreateAccount = false
                                localError = null
                                onClearError()
                            }
                        )
                        AuthModeTab(
                            label = stringResource(R.string.account_create),
                            selected = isCreateAccount,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("auth_mode_register_tab"),
                            onClick = {
                                isCreateAccount = true
                                localError = null
                                onClearError()
                            }
                        )
                    }
                }

                if (isCreateAccount) {
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it },
                        label = { Text("Name (optional)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_name_input"),
                        colors = dueWiseInputColors(),
                        shape = RoundedCornerShape(14.dp)
                    )
                }

                OutlinedTextField(
                    value = email,
                    onValueChange = {
                        email = it
                        localError = null
                        onClearError()
                    },
                    label = { Text("Email address") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auth_email_input"),
                    colors = dueWiseInputColors(),
                    shape = RoundedCornerShape(14.dp)
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        localError = null
                        onClearError()
                    },
                    label = { Text(if (isCreateAccount) "Password (10+ characters)" else "Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auth_password_input"),
                    colors = dueWiseInputColors(),
                    shape = RoundedCornerShape(14.dp)
                )

                if (isCreateAccount) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Default currency:",
                            style = MaterialTheme.typography.bodyMedium,
                            color = CoolAsh
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        listOf("₹", "$", "€", "£").forEach { sym ->
                            val selected = currency == sym
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) ElectricLime else SlateOnyx,
                                border = BorderStroke(1.dp, if (selected) ElectricLime else HairlineBorder),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { currency = sym }
                            ) {
                                Text(
                                    text = sym,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) ObsidianInk else PureMist,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = {
                        val cleanEmail = email.trim()
                        if (!cleanEmail.contains("@") || !cleanEmail.contains(".")) {
                            localError = "Please enter a valid email address."
                            return@Button
                        }
                        if (isCreateAccount && password.length < 10) {
                            localError = "Password must be at least 10 characters."
                            return@Button
                        }
                        if (password.isEmpty()) {
                            localError = "Please enter your password."
                            return@Button
                        }
                        if (isCreateAccount) {
                            onRegister(cleanEmail, password, displayName.takeIf { it.isNotBlank() }, currency)
                        } else {
                            onLogin(cleanEmail, password)
                        }
                    },
                    enabled = !cloud.isAuthBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("auth_submit_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ElectricLime,
                        contentColor = ObsidianInk
                    )
                ) {
                    if (cloud.isAuthBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = ObsidianInk,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(
                            text = if (isCreateAccount) {
                                stringResource(R.string.account_create)
                            } else {
                                stringResource(R.string.account_sign_in)
                            },
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = LayeredCharcoal,
            titleContentColor = PureMist,
            textContentColor = CoolAsh,
            title = { Text("Delete DueWise Cloud Account?") },
            text = {
                Text("This permanently disconnects your Gmail inboxes, revokes OAuth tokens, and erases all synced data in DueWise Cloud. Local SMS and manual items remain on this device.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        onDeleteAccount()
                    }
                ) {
                    Text("Delete Permanently", color = CoralOverdue, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(stringResource(R.string.action_cancel), color = PureMist)
                }
            }
        )
    }
}

@Composable
private fun AuthModeTab(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(9.dp),
        color = if (selected) ElectricLimeDim else SlateOnyx
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                ),
                color = if (selected) ElectricLime else CoolAsh
            )
        }
    }
}

@Composable
private fun GoogleGMark(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val strokeWidth = size.minDimension * 0.22f
        val inset = strokeWidth / 2f
        val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
        val topLeft = Offset(inset, inset)
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Butt)

        drawArc(
            color = Color(0xFFEA4335),
            startAngle = -145f,
            sweepAngle = 105f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke
        )
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 145f,
            sweepAngle = 70f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke
        )
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 40f,
            sweepAngle = 105f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke
        )
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -5f,
            sweepAngle = 50f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke
        )
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(size.width * 0.52f, size.height * 0.5f),
            end = Offset(size.width - inset * 0.4f, size.height * 0.5f),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Butt
        )
    }
}
