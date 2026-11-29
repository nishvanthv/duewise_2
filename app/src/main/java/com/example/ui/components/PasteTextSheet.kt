package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.CoolAsh
import com.example.ui.theme.ElectricLime
import com.example.ui.theme.LayeredCharcoal
import com.example.ui.theme.ObsidianInk
import com.example.ui.theme.PureMist

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PasteTextSheet(
    initialText: String = "",
    initialSourceLabel: String = "",
    onDismiss: () -> Unit,
    onExtract: (rawText: String, sourceLabel: String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var sourceLabel by remember(initialSourceLabel) { mutableStateOf(initialSourceLabel) }
    var rawText by remember(initialText) { mutableStateOf(initialText) }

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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Scan Pasted Mail or Text",
                style = MaterialTheme.typography.headlineMedium,
                color = PureMist
            )
            Text(
                text = "Paste an email from Outlook, Yahoo, or any app. DueWise extracts the plan, amount, and due date locally.",
                style = MaterialTheme.typography.bodyMedium,
                color = CoolAsh
            )

            OutlinedTextField(
                value = sourceLabel,
                onValueChange = { sourceLabel = it },
                label = { Text("Sender / App (optional, e.g., Outlook, Amazon)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = dueWiseInputColors(),
                shape = RoundedCornerShape(14.dp)
            )

            OutlinedTextField(
                value = rawText,
                onValueChange = { rawText = it },
                label = { Text("Paste email, SMS, or delivery message") },
                minLines = 4,
                maxLines = 7,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("paste_text_input"),
                colors = dueWiseInputColors(),
                shape = RoundedCornerShape(14.dp)
            )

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
                    Text("Cancel", color = CoolAsh)
                }

                Button(
                    onClick = {
                        if (rawText.isNotBlank()) {
                            onExtract(rawText, sourceLabel.ifBlank { "Pasted Text" })
                        }
                    },
                    enabled = rawText.isNotBlank(),
                    modifier = Modifier
                        .weight(2f)
                        .height(52.dp)
                        .testTag("extract_pasted_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ElectricLime,
                        contentColor = ObsidianInk
                    )
                ) {
                    Text(
                        text = "Extract Locally",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }
            }
        }
    }
}
