package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.DueItemEntity
import com.example.data.model.BillingCycle
import com.example.data.model.DueCategory
import com.example.ui.FormatUtils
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
fun AddEditItemSheet(
    existingItem: DueItemEntity?,
    initialCategory: DueCategory,
    defaultCurrency: String,
    onDismiss: () -> Unit,
    onSave: (
        existingId: Long?,
        title: String,
        amount: Double,
        currencySymbol: String,
        category: DueCategory,
        dueDateMillis: Long?,
        billingCycle: BillingCycle,
        note: String,
        existingEntity: DueItemEntity?
    ) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var title by remember(existingItem) { mutableStateOf(existingItem?.title.orEmpty()) }
    var amountText by remember(existingItem) {
        mutableStateOf(
            existingItem?.amount?.let {
                if (it % 1.0 == 0.0) it.toLong().toString() else it.toString()
            }.orEmpty()
        )
    }
    var currency by remember(existingItem) {
        mutableStateOf(existingItem?.currencySymbol ?: defaultCurrency)
    }
    var category by remember(existingItem, initialCategory) {
        mutableStateOf(existingItem?.category ?: initialCategory)
    }
    var dueDateMillis by remember(existingItem) {
        mutableStateOf<Long?>(existingItem?.dueDateMillis ?: FormatUtils.noonDaysFromNow(1))
    }
    var billingCycle by remember(existingItem) {
        mutableStateOf(
            existingItem?.billingCycle ?: when (initialCategory) {
                DueCategory.SUBSCRIPTION -> BillingCycle.MONTHLY
                DueCategory.COD, DueCategory.BILL -> BillingCycle.ONE_TIME
            }
        )
    }
    var note by remember(existingItem) { mutableStateOf(existingItem?.note.orEmpty()) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var showDatePicker by remember { mutableStateOf(false) }

    val currencies = listOf("₹", "$", "€", "£")
    val titleError = stringResource(R.string.error_title_required)
    val amountError = stringResource(R.string.error_amount_invalid)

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
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = if (existingItem == null) "Add Upcoming Payment" else "Edit Payment",
                style = MaterialTheme.typography.headlineMedium,
                color = PureMist
            )

            // Category Selector
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "CATEGORY",
                    style = MaterialTheme.typography.labelSmall,
                    color = CoolAsh
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DueCategory.entries.forEach { cat ->
                        val selected = category == cat
                        FilterChip(
                            selected = selected,
                            onClick = {
                                category = cat
                                if (cat == DueCategory.COD) {
                                    billingCycle = BillingCycle.ONE_TIME
                                } else if (cat == DueCategory.SUBSCRIPTION && billingCycle == BillingCycle.ONE_TIME) {
                                    billingCycle = BillingCycle.MONTHLY
                                }
                            },
                            label = {
                                Text(
                                    text = cat.label,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("category_chip_${cat.name.lowercase()}"),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricLime,
                                selectedLabelColor = ObsidianInk,
                                containerColor = SlateOnyx,
                                labelColor = CoolAsh
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = HairlineBorder,
                                selectedBorderColor = ElectricLime
                            )
                        )
                    }
                }
            }

            // Title input
            OutlinedTextField(
                value = title,
                onValueChange = {
                    title = it
                    errorText = null
                },
                label = { Text("App or Plan Name (e.g., Spotify Duo, Amazon COD)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("manual_title_input"),
                colors = dueWiseInputColors(),
                shape = RoundedCornerShape(14.dp)
            )

            // Amount + Currency row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { input ->
                        if (input.isEmpty() || input.matches(Regex("""^\d*\.?\d{0,2}$"""))) {
                            amountText = input
                            errorText = null
                        }
                    },
                    label = { Text("Amount") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("manual_amount_input"),
                    colors = dueWiseInputColors(),
                    shape = RoundedCornerShape(14.dp)
                )

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    currencies.forEach { sym ->
                        val isSelected = currency == sym
                        Surface(
                            modifier = Modifier
                                .testTag("currency_chip_$sym")
                                .clickable { currency = sym },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) ElectricLime else SlateOnyx,
                            border = BorderStroke(1.dp, if (isSelected) ElectricLime else HairlineBorder)
                        ) {
                            Text(
                                text = sym,
                                style = MaterialTheme.typography.titleMedium,
                                color = if (isSelected) ObsidianInk else PureMist,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)
                            )
                        }
                    }
                }
            }

            // Due Date quick picks + Calendar picker
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "DUE / DELIVERY DATE",
                    style = MaterialTheme.typography.labelSmall,
                    color = CoolAsh
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val quickOptions = listOf(
                        "Today" to FormatUtils.noonDaysFromNow(0),
                        "Tomorrow" to FormatUtils.noonDaysFromNow(1),
                        "+7 days" to FormatUtils.noonDaysFromNow(7),
                        "+30 days" to FormatUtils.noonDaysFromNow(30),
                        "No date" to null
                    )
                    quickOptions.forEach { (label, targetMillis) ->
                        val selected = if (targetMillis == null) {
                            dueDateMillis == null
                        } else {
                            dueDateMillis != null &&
                                FormatUtils.startOfDay(dueDateMillis!!) == FormatUtils.startOfDay(targetMillis)
                        }
                        FilterChip(
                            selected = selected,
                            onClick = { dueDateMillis = targetMillis },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricLimeDim,
                                selectedLabelColor = ElectricLime,
                                containerColor = SlateOnyx,
                                labelColor = CoolAsh
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = HairlineBorder,
                                selectedBorderColor = ElectricLime
                            )
                        )
                    }

                    FilterChip(
                        selected = false,
                        onClick = { showDatePicker = true },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.CalendarMonth,
                                contentDescription = "Pick custom date",
                                tint = ElectricLime
                            )
                        },
                        label = {
                            Text(dueDateMillis?.let { FormatUtils.shortDate(it) } ?: "Pick date")
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = SlateOnyx,
                            labelColor = PureMist
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = false,
                            borderColor = HairlineBorder
                        )
                    )
                }
            }

            // Billing cycle selector (hidden for COD)
            if (category != DueCategory.COD) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "BILLING CYCLE",
                        style = MaterialTheme.typography.labelSmall,
                        color = CoolAsh
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BillingCycle.entries.forEach { cycle ->
                            val selected = billingCycle == cycle
                            FilterChip(
                                selected = selected,
                                onClick = { billingCycle = cycle },
                                label = {
                                    Text(
                                        text = cycle.label,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = ElectricLimeDim,
                                    selectedLabelColor = ElectricLime,
                                    containerColor = SlateOnyx,
                                    labelColor = CoolAsh
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = selected,
                                    borderColor = HairlineBorder,
                                    selectedBorderColor = ElectricLime
                                )
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Optional note (order #, card ending, etc.)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = dueWiseInputColors(),
                shape = RoundedCornerShape(14.dp)
            )

            if (errorText != null) {
                Text(
                    text = errorText!!,
                    style = MaterialTheme.typography.bodyMedium,
                    color = CoralOverdue
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                ) {
                    Text(stringResource(R.string.action_cancel), color = CoolAsh)
                }

                Button(
                    onClick = {
                        val trimmedTitle = title.trim()
                        val parsedAmount = amountText.toDoubleOrNull()
                        when {
                            trimmedTitle.isEmpty() -> errorText = titleError
                            parsedAmount == null || parsedAmount <= 0.0 -> errorText = amountError
                            else -> onSave(
                                existingItem?.id,
                                trimmedTitle,
                                parsedAmount,
                                currency,
                                category,
                                dueDateMillis,
                                if (category == DueCategory.COD) BillingCycle.ONE_TIME else billingCycle,
                                note,
                                existingItem
                            )
                        }
                    },
                    modifier = Modifier
                        .weight(2f)
                        .height(52.dp)
                        .testTag("save_manual_item_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ElectricLime,
                        contentColor = ObsidianInk
                    )
                ) {
                    Text(
                        text = stringResource(R.string.action_save),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }
            }
        }
    }

    if (showDatePicker) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = dueDateMillis ?: System.currentTimeMillis()
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        pickerState.selectedDateMillis?.let { dueDateMillis = it }
                        showDatePicker = false
                    }
                ) {
                    Text("Set", color = ElectricLime)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Cancel", color = CoolAsh)
                }
            }
        ) {
            DatePicker(state = pickerState)
        }
    }
}

@Composable
fun dueWiseInputColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = ElectricLime,
    unfocusedBorderColor = HairlineBorder,
    focusedLabelColor = ElectricLime,
    unfocusedLabelColor = CoolAsh,
    focusedTextColor = PureMist,
    unfocusedTextColor = PureMist,
    cursorColor = ElectricLime,
    focusedContainerColor = SlateOnyx,
    unfocusedContainerColor = SlateOnyx
)
