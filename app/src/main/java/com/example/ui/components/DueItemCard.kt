package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.LocalShipping
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.DueItemEntity
import com.example.data.model.BillingCycle
import com.example.data.model.DueCategory
import com.example.ui.DueUrgency
import com.example.ui.FormatUtils
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.AmberAlertDim
import com.example.ui.theme.CoolAsh
import com.example.ui.theme.CoralOverdue
import com.example.ui.theme.CoralOverdueDim
import com.example.ui.theme.ElectricLime
import com.example.ui.theme.ElectricLimeDim
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.LayeredCharcoal
import com.example.ui.theme.MutedSteel
import com.example.ui.theme.PureMist
import com.example.ui.theme.SlateOnyx

@Composable
fun DueItemCard(
    item: DueItemEntity,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isLowPriority: Boolean = false
) {
    val (dueLabel, urgency) = FormatUtils.formatDueLabel(item.dueDateMillis, item.isPaidOrCompleted)
    val categoryIcon = when {
        item.isPaidOrCompleted -> Icons.Outlined.CheckCircle
        item.category == DueCategory.SUBSCRIPTION -> Icons.Outlined.Autorenew
        item.category == DueCategory.COD -> Icons.Outlined.LocalShipping
        else -> Icons.Outlined.ReceiptLong
    }

    val iconTint = when (urgency) {
        DueUrgency.OVERDUE -> if (isLowPriority) CoralOverdue.copy(alpha = 0.8f) else CoralOverdue
        DueUrgency.URGENT -> AmberAlert
        DueUrgency.COMPLETED -> EmeraldSuccess
        DueUrgency.NORMAL -> ElectricLime
    }

    val iconContainer = when (urgency) {
        DueUrgency.OVERDUE -> if (isLowPriority) SlateOnyx else CoralOverdueDim
        DueUrgency.URGENT -> AmberAlertDim
        DueUrgency.COMPLETED -> SlateOnyx
        DueUrgency.NORMAL -> ElectricLimeDim
    }

    val borderColor = when {
        isLowPriority -> HairlineBorder.copy(alpha = 0.7f)
        urgency == DueUrgency.OVERDUE -> CoralOverdue.copy(alpha = 0.45f)
        urgency == DueUrgency.URGENT -> AmberAlert.copy(alpha = 0.4f)
        else -> HairlineBorder
    }

    val cardAlpha = when {
        item.isPaidOrCompleted && isLowPriority -> 0.52f
        item.isPaidOrCompleted -> 0.6f
        isLowPriority -> 0.78f
        else -> 1f
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("due_item_card_${item.id}")
            .alpha(cardAlpha)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = if (isLowPriority) LayeredCharcoal.copy(alpha = 0.72f) else LayeredCharcoal,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(iconContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = categoryIcon,
                    contentDescription = item.category.label,
                    tint = iconTint,
                    modifier = Modifier.size(22.dp)
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        textDecoration = if (item.isPaidOrCompleted) TextDecoration.LineThrough else TextDecoration.None
                    ),
                    color = PureMist,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = dueLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = when (urgency) {
                            DueUrgency.OVERDUE -> CoralOverdue
                            DueUrgency.URGENT -> AmberAlert
                            else -> CoolAsh
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )

                    val distinctBadges = item.sourceBadges
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .distinct()
                        .ifEmpty { listOf(item.sourceType.badge) }
                    val chipText = when {
                        item.mergedCount > 1 && distinctBadges.size > 1 ->
                            "${distinctBadges.joinToString("+")} · ${item.mergedCount}"
                        item.mergedCount > 1 ->
                            "${distinctBadges.first()} · ${item.mergedCount}"
                        else ->
                            distinctBadges.first()
                    }
                    SourceChip(text = chipText)
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = FormatUtils.formatCurrency(item.amount, item.currencySymbol),
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = if (item.isPaidOrCompleted) CoolAsh else PureMist
                )

                if (item.billingCycle != BillingCycle.ONE_TIME) {
                    Text(
                        text = item.billingCycle.label.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MutedSteel
                    )
                } else if (item.category == DueCategory.COD && !item.isPaidOrCompleted) {
                    Text(
                        text = "PAY ON DELIVERY",
                        style = MaterialTheme.typography.labelSmall,
                        color = AmberAlert
                    )
                }
            }
        }
    }
}

@Composable
fun SourceChip(text: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = SlateOnyx,
        border = BorderStroke(1.dp, HairlineBorder)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = CoolAsh,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
