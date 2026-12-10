package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.LocalShipping
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.DueItemEntity
import com.example.data.local.NotificationPrefsState
import com.example.data.model.BillingCycle
import com.example.data.model.DueCategory
import com.example.ui.components.AccountAuthSheet
import com.example.ui.components.AddEditItemSheet
import com.example.ui.components.DueItemCard
import com.example.ui.components.ItemDetailSheet
import com.example.ui.components.PasteTextSheet
import com.example.ui.components.SourcesBottomSheet
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.AmberAlertDim
import com.example.ui.theme.CoolAsh
import com.example.ui.theme.ElectricLime
import com.example.ui.theme.ElectricLimeDim
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.LayeredCharcoal
import com.example.ui.theme.MutedSteel
import com.example.ui.theme.ObsidianInk
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.PureMist
import com.example.ui.theme.SlateOnyx

@Composable
fun DueWiseScreen(
    uiState: DueWiseUiState,
    onScanNowClick: () -> Unit,
    onLinkGmailClick: () -> Unit,
    onTabSelected: (DueCategory) -> Unit,
    onToggleShowCompleted: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenAccount: () -> Unit,
    onOpenAddManual: () -> Unit,
    onOpenDetail: (DueItemEntity) -> Unit,
    onOpenEdit: (DueItemEntity) -> Unit,
    onOpenPasteText: () -> Unit,
    onDismissSheet: () -> Unit,
    onDismissBanner: () -> Unit,
    onSaveManualItem: (
        existingId: Long?,
        title: String,
        amount: Double,
        currencySymbol: String,
        category: DueCategory,
        dueDateMillis: Long?,
        billingCycle: BillingCycle,
        note: String,
        existingEntity: DueItemEntity?
    ) -> Unit,
    onToggleCompleted: (DueItemEntity) -> Unit,
    onDeleteItem: (DueItemEntity) -> Unit,
    onUndoLastAction: () -> Unit,
    onClearUndoItem: () -> Unit,
    onRequestSmsPermission: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onRequestPostNotificationsPermission: () -> Unit,
    onDisconnectGmailAccount: (accountId: String, email: String, purgeItems: Boolean) -> Unit,
    onToggleAccountAllInbox: (accountId: String, enabled: Boolean) -> Unit,
    onUpdateNotificationPrefs: (NotificationPrefsState) -> Unit,
    onClearGmailError: () -> Unit,
    onExtractPastedText: (rawText: String, sourceLabel: String) -> Unit,
    onLogin: (email: String, password: String) -> Unit,
    onRegister: (email: String, password: String, displayName: String?, currency: String) -> Unit,
    onSyncCloudNow: () -> Unit,
    onLogout: () -> Unit,
    onDeleteAccount: () -> Unit,
    onClearAuthError: () -> Unit,
    onGoogleSignIn: (currency: String) -> Unit = {}
) {
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.recentlyRemovedItem) {
        val removed = uiState.recentlyRemovedItem ?: return@LaunchedEffect
        val actionResult = snackbarHostState.showSnackbar(
            message = "Updated \"${removed.title}\"",
            actionLabel = "Undo",
            duration = SnackbarDuration.Short
        )
        if (actionResult == SnackbarResult.ActionPerformed) {
            onUndoLastAction()
        } else {
            onClearUndoItem()
        }
    }

    val todayStart = remember(uiState.allItems, uiState.selectedTab) {
        FormatUtils.startOfDay(System.currentTimeMillis())
    }
    val upcomingItems = remember(uiState.allItems, uiState.selectedTab, uiState.showCompleted, todayStart) {
        uiState.upcomingItemsForTab(uiState.selectedTab, todayStart)
    }
    val pastDateItems = remember(uiState.allItems, uiState.selectedTab, uiState.showCompleted, todayStart) {
        uiState.pastDateItemsForTab(uiState.selectedTab, todayStart)
    }
    var isPastSectionExpanded by rememberSaveable(uiState.selectedTab) {
        mutableStateOf(false)
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianVoid),
        containerColor = ObsidianVoid,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onOpenAddManual,
                modifier = Modifier.testTag("add_manual_button"),
                shape = RoundedCornerShape(18.dp),
                containerColor = ElectricLime,
                contentColor = ObsidianInk,
                icon = {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = stringResource(R.string.add_manual)
                    )
                },
                text = {
                    Text(
                        text = stringResource(R.string.add_manual),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 640.dp)
                    .padding(horizontal = 20.dp)
            ) {
                TopHeaderBar(
                    isScanning = uiState.isScanning,
                    activeSourcesCount = uiState.sources.activeSourceCount,
                    cloud = uiState.cloud,
                    onOpenAccount = onOpenAccount,
                    onOpenSources = onOpenSources,
                    onScanNowClick = onScanNowClick
                )

                if (uiState.cloud.isSignedIn && !uiState.cloud.isOnline) {
                    Spacer(modifier = Modifier.height(10.dp))
                    OfflineCachedStrip(pendingSyncCount = uiState.cloud.pendingSyncCount)
                }

                Spacer(modifier = Modifier.height(16.dp))

                HeroTotalStrip(
                    selectedTab = uiState.selectedTab,
                    totalAmount = uiState.totalDueForSelectedTab(todayStart),
                    currencySymbol = uiState.primaryCurrencyForSelectedTab(todayStart),
                    upcomingActiveCount = uiState.upcomingActiveCountForTab(uiState.selectedTab, todayStart),
                    pastActiveCount = uiState.pastDateActiveCountForTab(uiState.selectedTab, todayStart),
                    completedCount = uiState.completedCountForTab(uiState.selectedTab),
                    nextDueItem = uiState.nextDueItemForSelectedTab(todayStart),
                    showCompleted = uiState.showCompleted,
                    onToggleShowCompleted = onToggleShowCompleted
                )

                Spacer(modifier = Modifier.height(18.dp))

                CategoryTabRow(
                    selectedTab = uiState.selectedTab,
                    countForTab = { uiState.activeCountForTab(it) },
                    onTabSelected = onTabSelected
                )

                AnimatedVisibility(
                    visible = uiState.scanBanner != null,
                    enter = fadeIn(tween(200)),
                    exit = fadeOut(tween(150))
                ) {
                    uiState.scanBanner?.let { banner ->
                        ScanFeedbackBanner(
                            banner = banner,
                            onDismiss = onDismissBanner,
                            modifier = Modifier.padding(top = 12.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                if (upcomingItems.isEmpty() && pastDateItems.isEmpty()) {
                    EmptyCategoryState(
                        category = uiState.selectedTab,
                        linkedGmailCount = uiState.sources.linkedGmailAccounts.size,
                        onLinkGmailClick = onLinkGmailClick,
                        onOpenSources = onOpenSources,
                        onAddManual = onOpenAddManual,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .testTag("due_items_list"),
                        contentPadding = PaddingValues(bottom = 96.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (upcomingItems.isNotEmpty()) {
                            items(
                                items = upcomingItems,
                                key = { it.id }
                            ) { item ->
                                DueItemCard(
                                    item = item,
                                    onClick = { onOpenDetail(item) }
                                )
                            }
                        } else {
                            item(key = "no_upcoming_notice") {
                                EmptyUpcomingNoticeCard(
                                    modifier = Modifier.testTag("no_upcoming_notice")
                                )
                            }
                        }

                        if (pastDateItems.isNotEmpty()) {
                            item(key = "past_payments_dropdown_header") {
                                val pastTotalAmount = pastDateItems
                                    .filter { !it.isPaidOrCompleted }
                                    .sumOf { it.amount }
                                val pastCurrency = pastDateItems
                                    .firstOrNull { !it.isPaidOrCompleted }
                                    ?.currencySymbol
                                    ?: uiState.primaryCurrencyForSelectedTab(todayStart)

                                PastPaymentsDropdownHeader(
                                    count = pastDateItems.size,
                                    unpaidTotal = pastTotalAmount,
                                    currencySymbol = pastCurrency,
                                    isExpanded = isPastSectionExpanded,
                                    onToggle = { isPastSectionExpanded = !isPastSectionExpanded },
                                    modifier = Modifier.padding(top = if (upcomingItems.isNotEmpty()) 6.dp else 0.dp)
                                )
                            }

                            if (isPastSectionExpanded) {
                                items(
                                    items = pastDateItems,
                                    key = { "past_${it.id}" }
                                ) { item ->
                                    DueItemCard(
                                        item = item,
                                        onClick = { onOpenDetail(item) },
                                        isLowPriority = true
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    when (val sheet = uiState.activeSheet) {
        is ActiveSheet.Sources -> {
            SourcesBottomSheet(
                sources = uiState.sources,
                cloud = uiState.cloud,
                onDismiss = onDismissSheet,
                onOpenAccountSheet = onOpenAccount,
                onRequestSmsPermission = onRequestSmsPermission,
                onOpenNotificationAccess = onOpenNotificationAccess,
                onRequestPostNotificationsPermission = onRequestPostNotificationsPermission,
                onLinkGmail = onLinkGmailClick,
                onDisconnectGmail = onDisconnectGmailAccount,
                onToggleAccountAllInbox = onToggleAccountAllInbox,
                onUpdateNotificationPrefs = onUpdateNotificationPrefs,
                onClearGmailError = onClearGmailError,
                onOpenPasteText = onOpenPasteText,
                onScanNow = onScanNowClick
            )
        }
        is ActiveSheet.Account -> {
            AccountAuthSheet(
                cloud = uiState.cloud,
                defaultCurrency = uiState.defaultCurrencySymbol,
                onDismiss = onDismissSheet,
                onLogin = onLogin,
                onRegister = onRegister,
                onSyncNow = onSyncCloudNow,
                onLogout = onLogout,
                onDeleteAccount = onDeleteAccount,
                onClearError = onClearAuthError,
                onGoogleSignIn = onGoogleSignIn
            )
        }
        is ActiveSheet.AddEdit -> {
            AddEditItemSheet(
                existingItem = sheet.item,
                initialCategory = uiState.selectedTab,
                defaultCurrency = uiState.defaultCurrencySymbol,
                onDismiss = onDismissSheet,
                onSave = onSaveManualItem
            )
        }
        is ActiveSheet.Detail -> {
            ItemDetailSheet(
                item = sheet.item,
                onDismiss = onDismissSheet,
                onToggleCompleted = { onToggleCompleted(sheet.item) },
                onEdit = { onOpenEdit(sheet.item) },
                onDelete = { onDeleteItem(sheet.item) }
            )
        }
        is ActiveSheet.PasteText -> {
            PasteTextSheet(
                initialText = sheet.initialText,
                initialSourceLabel = sheet.initialSourceLabel,
                onDismiss = onDismissSheet,
                onExtract = onExtractPastedText
            )
        }
        null -> Unit
    }
}

@Composable
private fun TopHeaderBar(
    isScanning: Boolean,
    activeSourcesCount: Int,
    cloud: CloudAccountState,
    onOpenAccount: () -> Unit,
    onOpenSources: () -> Unit,
    onScanNowClick: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "scanPulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(
            animation = tween(650),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = PureMist
            )
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = LayeredCharcoal,
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenAccount)
                    .testTag("header_status_badge")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    val (badgeIcon, badgeText, badgeTint) = when {
                        cloud.isSignedIn && !cloud.isOnline -> Triple(
                            Icons.Outlined.CloudOff,
                            stringResource(R.string.offline_badge),
                            AmberAlert
                        )
                        cloud.isSignedIn -> Triple(
                            Icons.Outlined.CloudDone,
                            stringResource(R.string.cloud_synced_badge),
                            ElectricLime
                        )
                        else -> Triple(
                            Icons.Outlined.Lock,
                            stringResource(R.string.local_only_badge),
                            ElectricLime
                        )
                    }
                    Icon(
                        imageVector = badgeIcon,
                        contentDescription = badgeText,
                        tint = badgeTint,
                        modifier = Modifier.size(11.dp)
                    )
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = CoolAsh
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = LayeredCharcoal,
                border = BorderStroke(
                    1.dp,
                    if (cloud.isSignedIn) ElectricLime.copy(alpha = 0.5f) else HairlineBorder
                ),
                modifier = Modifier
                    .size(48.dp)
                    .testTag("account_button")
                    .clip(CircleShape)
                    .clickable(onClick = onOpenAccount)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (cloud.isSignedIn) {
                        val initial = (cloud.displayName?.firstOrNull()
                            ?: cloud.userEmail?.firstOrNull()
                            ?: 'D').uppercaseChar().toString()
                        Text(
                            text = initial,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = ElectricLime
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.AccountCircle,
                            contentDescription = "Sign in to DueWise Cloud",
                            tint = PureMist,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
            }

            Box(contentAlignment = Alignment.TopEnd) {
                Surface(
                    shape = CircleShape,
                    color = LayeredCharcoal,
                    border = BorderStroke(1.dp, HairlineBorder),
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("sources_button")
                        .clip(CircleShape)
                        .clickable(onClick = onOpenSources)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = "Manage scan sources and Gmail",
                            tint = PureMist,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                if (activeSourcesCount > 0) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(ElectricLime),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = activeSourcesCount.toString(),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = ObsidianInk
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = ElectricLime,
                modifier = Modifier
                    .height(48.dp)
                    .alpha(if (isScanning) pulseAlpha else 1f)
                    .testTag("scan_now_button")
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(enabled = !isScanning, onClick = onScanNowClick)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isScanning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = ObsidianInk,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Radar,
                            contentDescription = stringResource(R.string.scan_now),
                            tint = ObsidianInk,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Text(
                        text = if (isScanning) stringResource(R.string.scanning_now) else stringResource(R.string.scan_now),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = ObsidianInk
                    )
                }
            }
        }
    }
}

@Composable
private fun OfflineCachedStrip(pendingSyncCount: Int) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = AmberAlertDim,
        border = BorderStroke(1.dp, AmberAlert.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("offline_cached_strip")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.CloudOff,
                contentDescription = null,
                tint = AmberAlert,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = if (pendingSyncCount > 0) {
                    "Offline — showing cached data ($pendingSyncCount change(s) queued to sync)"
                } else {
                    "Offline — showing cached data"
                },
                style = MaterialTheme.typography.bodySmall,
                color = PureMist
            )
        }
    }
}

@Composable
private fun HeroTotalStrip(
    selectedTab: DueCategory,
    totalAmount: Double,
    currencySymbol: String,
    upcomingActiveCount: Int,
    pastActiveCount: Int,
    completedCount: Int,
    nextDueItem: DueItemEntity?,
    showCompleted: Boolean,
    onToggleShowCompleted: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = LayeredCharcoal,
        border = BorderStroke(1.dp, HairlineBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "UPCOMING ${selectedTab.label.uppercase()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = CoolAsh
                )

                if (completedCount > 0) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (showCompleted) ElectricLimeDim else SlateOnyx,
                        modifier = Modifier
                            .testTag("toggle_completed_chip")
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onToggleShowCompleted)
                    ) {
                        Text(
                            text = if (showCompleted) "Hide Paid ($completedCount)" else "Paid ($completedCount)",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (showCompleted) ElectricLime else CoolAsh,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            Text(
                text = FormatUtils.formatCurrency(totalAmount, currencySymbol),
                style = MaterialTheme.typography.displayLarge,
                color = PureMist,
                modifier = Modifier.testTag("hero_total_amount")
            )

            val nextLine = when {
                upcomingActiveCount > 0 && nextDueItem != null -> {
                    val (dueText, _) = FormatUtils.formatDueLabel(nextDueItem.dueDateMillis, false)
                    "$upcomingActiveCount upcoming · Next: ${nextDueItem.title} ($dueText)"
                }
                upcomingActiveCount > 0 -> {
                    val base = "$upcomingActiveCount upcoming item${if (upcomingActiveCount == 1) "" else "s"}"
                    if (pastActiveCount > 0) "$base · $pastActiveCount past" else base
                }
                pastActiveCount > 0 -> {
                    "No upcoming · $pastActiveCount past-date item${if (pastActiveCount == 1) "" else "s"}"
                }
                else -> "No pending obligations"
            }

            Text(
                text = nextLine,
                style = MaterialTheme.typography.bodyMedium,
                color = when {
                    upcomingActiveCount > 0 -> ElectricLime
                    pastActiveCount > 0 -> CoolAsh
                    else -> MutedSteel
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EmptyUpcomingNoticeCard(
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = LayeredCharcoal.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, HairlineBorder.copy(alpha = 0.7f))
    ) {
        Text(
            text = stringResource(R.string.no_upcoming_in_section),
            style = MaterialTheme.typography.bodyMedium,
            color = CoolAsh,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
        )
    }
}

@Composable
private fun PastPaymentsDropdownHeader(
    count: Int,
    unpaidTotal: Double,
    currencySymbol: String,
    isExpanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("past_payments_dropdown")
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onToggle),
        shape = RoundedCornerShape(14.dp),
        color = LayeredCharcoal.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, HairlineBorder.copy(alpha = 0.75f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.History,
                contentDescription = null,
                tint = MutedSteel,
                modifier = Modifier.size(18.dp)
            )

            Text(
                text = stringResource(R.string.past_payments_title),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = CoolAsh
            )

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(SlateOnyx)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = CoolAsh
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            if (unpaidTotal > 0.0) {
                Text(
                    text = FormatUtils.formatCurrency(unpaidTotal, currencySymbol),
                    style = MaterialTheme.typography.labelMedium,
                    color = MutedSteel
                )
            }

            Icon(
                imageVector = if (isExpanded) {
                    Icons.Outlined.KeyboardArrowUp
                } else {
                    Icons.Outlined.KeyboardArrowDown
                },
                contentDescription = if (isExpanded) {
                    "Collapse past-date payments"
                } else {
                    "Expand past-date payments"
                },
                tint = CoolAsh,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun CategoryTabRow(
    selectedTab: DueCategory,
    countForTab: (DueCategory) -> Int,
    onTabSelected: (DueCategory) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = LayeredCharcoal,
        border = BorderStroke(1.dp, HairlineBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            DueCategory.entries.forEach { category ->
                val isSelected = selectedTab == category
                val count = countForTab(category)
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("tab_${category.name.lowercase()}")
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onTabSelected(category) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) ElectricLime else LayeredCharcoal
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = category.label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = if (isSelected) ObsidianInk else CoolAsh,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (count > 0) {
                            Spacer(modifier = Modifier.width(5.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        if (isSelected) ObsidianInk.copy(alpha = 0.14f) else SlateOnyx
                                    )
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = count.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSelected) ObsidianInk else PureMist
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScanFeedbackBanner(
    banner: ScanBannerMessage,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor = if (banner.isWarning) AmberAlertDim else ElectricLimeDim
    val borderColor = if (banner.isWarning) AmberAlert.copy(alpha = 0.5f) else ElectricLime.copy(alpha = 0.45f)
    val accent = if (banner.isWarning) AmberAlert else ElectricLime

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("scan_feedback_banner"),
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = banner.text,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = PureMist,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Dismiss scan message",
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun EmptyCategoryState(
    category: DueCategory,
    linkedGmailCount: Int,
    onLinkGmailClick: () -> Unit,
    onOpenSources: () -> Unit,
    onAddManual: () -> Unit,
    modifier: Modifier = Modifier
) {
    val (icon, titleRes, descRes) = when (category) {
        DueCategory.SUBSCRIPTION -> Triple(
            Icons.Outlined.Autorenew,
            R.string.empty_subscriptions_title,
            R.string.empty_subscriptions_desc
        )
        DueCategory.COD -> Triple(
            Icons.Outlined.LocalShipping,
            R.string.empty_cod_title,
            R.string.empty_cod_desc
        )
        DueCategory.BILL -> Triple(
            Icons.Outlined.ReceiptLong,
            R.string.empty_bills_title,
            R.string.empty_bills_desc
        )
    }

    Column(
        modifier = modifier.padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(LayeredCharcoal),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ElectricLime,
                modifier = Modifier.size(30.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleLarge,
            color = PureMist,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = stringResource(descRes),
            style = MaterialTheme.typography.bodyMedium,
            color = CoolAsh,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(20.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = SlateOnyx,
                border = BorderStroke(1.dp, ElectricLime.copy(alpha = 0.5f)),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("empty_link_gmail_button")
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onLinkGmailClick)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Mail,
                        contentDescription = null,
                        tint = ElectricLime,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (linkedGmailCount == 0) {
                            stringResource(R.string.link_gmail_action)
                        } else {
                            stringResource(R.string.link_another_gmail_action)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = ElectricLime
                    )
                }
            }

            TextButton(
                onClick = onOpenSources,
                modifier = Modifier.height(48.dp)
            ) {
                Text(
                    text = "Sources",
                    style = MaterialTheme.typography.labelLarge,
                    color = PureMist
                )
            }

            TextButton(
                onClick = onAddManual,
                modifier = Modifier.height(48.dp)
            ) {
                Text(
                    text = "Add",
                    style = MaterialTheme.typography.labelLarge,
                    color = CoolAsh
                )
            }
        }
    }
}

@androidx.compose.ui.tooling.preview.Preview(showBackground = true)
@Composable
private fun DueWiseScreenPreview() {
    com.example.ui.theme.DueWiseTheme {
        DueWiseScreen(
            uiState = DueWiseUiState(
                allItems = listOf(
                    DueItemEntity(
                        id = 1L,
                        title = "Spotify Duo",
                        amount = 149.0,
                        currencySymbol = "₹",
                        category = DueCategory.SUBSCRIPTION,
                        dueDateMillis = FormatUtils.noonDaysFromNow(2),
                        billingCycle = BillingCycle.MONTHLY,
                        sourceFingerprint = "preview_1"
                    )
                )
            ),
            onScanNowClick = {},
            onLinkGmailClick = {},
            onTabSelected = {},
            onToggleShowCompleted = {},
            onOpenSources = {},
            onOpenAccount = {},
            onOpenAddManual = {},
            onOpenDetail = {},
            onOpenEdit = {},
            onOpenPasteText = {},
            onDismissSheet = {},
            onDismissBanner = {},
            onSaveManualItem = { _, _, _, _, _, _, _, _, _ -> },
            onToggleCompleted = {},
            onDeleteItem = {},
            onUndoLastAction = {},
            onClearUndoItem = {},
            onRequestSmsPermission = {},
            onOpenNotificationAccess = {},
            onRequestPostNotificationsPermission = {},
            onDisconnectGmailAccount = { _, _, _ -> },
            onToggleAccountAllInbox = { _, _ -> },
            onUpdateNotificationPrefs = {},
            onClearGmailError = {},
            onExtractPastedText = { _, _ -> },
            onLogin = { _, _ -> },
            onRegister = { _, _, _, _ -> },
            onSyncCloudNow = {},
            onLogout = {},
            onDeleteAccount = {},
            onClearAuthError = {},
            onGoogleSignIn = {}
        )
    }
}
