package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.DueItemEntity
import com.example.data.model.DueCategory
import com.example.ui.FormatUtils
import com.example.ui.theme.CoolAsh
import com.example.ui.theme.CoralOverdue
import com.example.ui.theme.ElectricLime
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.LayeredCharcoal
import com.example.ui.theme.ObsidianInk
import com.example.ui.theme.PureMist
import com.example.ui.theme.SlateOnyx

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemDetailSheet(
    item: DueItemEntity,
    onDismiss: () -> Unit,
    onToggleCompleted: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LayeredCharcoal,
        contentColor = PureMist
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = item.category.label.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricLime
                    )
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.headlineMedium,
                        color = PureMist
                    )
                }

                Text(
                    text = FormatUtils.formatCurrency(item.amount, item.currencySymbol),
                    style = MaterialTheme.typography.displaySmall,
                    color = ElectricLime
                )
            }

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
                    DetailLine(
                        label = "Due Date",
                        value = item.dueDateMillis?.let { FormatUtils.fullDate(it) } ?: "No fixed date"
                    )
                    DetailLine(label = "Cycle", value = item.billingCycle.label)
                    val badgeSummary = item.sourceBadges
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .distinct()
                        .joinToString(" + ")
                        .ifBlank { item.sourceType.badge }
                    val clubLabel = if (item.mergedCount > 1) {
                        "$badgeSummary (${item.mergedCount} messages clubbed)"
                    } else {
                        badgeSummary
                    }
                    DetailLine(
                        label = "Source",
                        value = "$clubLabel${if (item.sourceSender.isNotBlank()) " · ${item.sourceSender}" else ""}"
                    )
                    val formattedRef = com.example.scanner.PaymentDeduplicator.formatDisplayReferences(
                        com.example.scanner.PaymentDeduplicator.parseSerializedKeys(item.referenceKeys)
                    )
                    if (formattedRef.isNotBlank()) {
                        DetailLine(label = "Ref / Order", value = formattedRef)
                    }
                    if (item.note.isNotBlank()) {
                        DetailLine(label = "Note", value = item.note)
                    }
                }
            }

            if (item.rawSnippet.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SlateOnyx,
                    border = BorderStroke(1.dp, HairlineBorder)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "DETECTED MESSAGE (LOCAL ONLY)",
                            style = MaterialTheme.typography.labelSmall,
                            color = CoolAsh
                        )
                        Text(
                            text = item.rawSnippet,
                            style = MaterialTheme.typography.bodyMedium,
                            color = PureMist
                        )
                    }
                }
            }

            Button(
                onClick = onToggleCompleted,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("detail_toggle_paid_button"),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElectricLime,
                    contentColor = ObsidianInk
                )
            ) {
                val actionText = when {
                    item.isPaidOrCompleted -> stringResource(R.string.action_reopen)
                    item.category == DueCategory.COD -> stringResource(R.string.action_mark_delivered)
                    else -> stringResource(R.string.action_mark_paid)
                }
                Text(
                    text = actionText,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onEdit,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("detail_edit_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HairlineBorder)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = null,
                        tint = PureMist,
                        modifier = Modifier.padding(end = 6.dp)
                    )
                    Text("Edit", color = PureMist)
                }

                OutlinedButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("detail_delete_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, CoralOverdue.copy(alpha = 0.5f))
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = null,
                        tint = CoralOverdue,
                        modifier = Modifier.padding(end = 6.dp)
                    )
                    Text(stringResource(R.string.action_delete), color = CoralOverdue)
                }
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = CoolAsh
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = PureMist
        )
    }
}
