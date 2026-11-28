package com.montecarlo.ledger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.montecarlo.ledger.GlassTokens
import com.montecarlo.ledger.data.PaymentEntity
import com.montecarlo.ledger.domain.DomainRules
import com.montecarlo.ledger.processing.PaymentSchedule
import java.time.LocalDate
import com.montecarlo.ledger.util.DollarParseResult
import com.montecarlo.ledger.util.LedgerDate
import com.montecarlo.ledger.util.parseDollars

data class BillPrefill(
    val name: String,
    val suggestedCategory: String? = null,
    val recurrence: String = "Monthly",
    val nextDate: String = LocalDate.now().plusMonths(1).toString(),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPaymentScreen(
    onSave: (PaymentEntity) -> Unit,
    onDismiss: () -> Unit,
    initialDraft: BillPrefill? = null,
) {
    var name by remember(initialDraft) { mutableStateOf(initialDraft?.name.orEmpty()) }
    var amountDollars by remember { mutableStateOf("") }
    var recurrence by remember(initialDraft) { mutableStateOf(initialDraft?.recurrence ?: "Monthly") }
    var intervalDaysText by remember { mutableStateOf("30") }
    var dueDateText by remember(initialDraft) { mutableStateOf(initialDraft?.nextDate ?: LocalDate.now().plusMonths(1).toString()) }
    var isAutoWithdraw by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    val keyboardController = LocalSoftwareKeyboardController.current

    Column(
        modifier = Modifier
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "Add a bill or subscription.",
            style = MaterialTheme.typography.bodyMedium
        )
        initialDraft?.suggestedCategory?.takeIf { it.isNotBlank() }?.let {
            Text("Suggested category: $it", style = MaterialTheme.typography.labelSmall, color = GlassTokens.TextSecondary)
        }
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Bill or subscription") },
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "Bill name input field" }
        )

        OutlinedTextField(
            value = amountDollars,
            onValueChange = {
                amountDollars = it
                errorMessage = ""
            },
            label = { Text("Amount ($)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "Bill amount input field" }
        )

        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { shouldExpand ->
                expanded = shouldExpand
                if (shouldExpand) keyboardController?.hide()
            }
        ) {
            OutlinedTextField(
                value = recurrence,
                onValueChange = {},
                readOnly = true,
                label = { Text("Recurrence") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true)
                    .fillMaxWidth()
                    .semantics { contentDescription = "Bill recurrence selector" }
            )
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                PaymentSchedule.recurrenceOptions.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option) },
                        onClick = {
                            recurrence = option
                            expanded = false
                        }
                    )
                }
            }
        }

        if (recurrence == "Custom") {
            OutlinedTextField(
                value = intervalDaysText,
                onValueChange = { intervalDaysText = it.filter(Char::isDigit); errorMessage = "" },
                label = { Text("Repeat every (days)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Custom bill interval days" },
            )
        }

        ScheduleDatePickerField(
            label = "Next due date",
            dateText = dueDateText,
            displayText = dueDateText.formatDateDisplay(),
            onDateSelected = { dueDateText = it }
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Auto-pay from bank", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Bill is automatically withdrawn — won't appear as overdue.",
                    style = MaterialTheme.typography.bodySmall,
                    color = androidx.compose.ui.graphics.Color.Gray
                )
            }
            Switch(checked = isAutoWithdraw, onCheckedChange = { isAutoWithdraw = it })
        }

        if (errorMessage.isNotBlank()) {
            Text(
                text = errorMessage,
                color = androidx.compose.ui.graphics.Color.Red,
                modifier = Modifier.semantics { contentDescription = "Error message" }
            )
        }

        androidx.compose.foundation.layout.Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            androidx.compose.material3.TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = "Cancel button" }
            ) {
                Text("Cancel")
            }
            AppPrimaryButton(
                text = "Save",
                onClick = {
                    val cents = when (val parsed = parseDollars(amountDollars)) {
                        is DollarParseResult.Valid -> parsed.cents
                        else -> 0L
                    }
                    val validation = DomainRules.validatePaymentSign(cents)
                    val dueDate = LedgerDate.parseIsoOrNull(dueDateText)
                    val dueDay = dueDate?.takeIf { recurrence.usesMonthlyAnchor() }?.dayOfMonth
                    val intervalDays = if (recurrence == "Custom") intervalDaysText.toIntOrNull() else null

                    if (name.isBlank()) {
                        errorMessage = "Bill name is required"
                    } else if (cents <= 0L || validation.isFailure) {
                        errorMessage = validation.exceptionOrNull()?.message ?: "Invalid payment amount"
                    } else if (dueDate == null) {
                        errorMessage = "Enter a valid next due date"
                    } else if (recurrence == "Custom" && (intervalDays == null || intervalDays !in 1..730)) {
                        errorMessage = "Enter an interval from 1 to 730 days"
                    } else {
                        val today = LocalDate.now()
                        val nextDate = PaymentSchedule.resolveNextPaymentDate(today, recurrence, dueDay, dueDate, intervalDays)
                        if (nextDate == null) {
                            errorMessage = "Enter a valid next due date"
                        } else {
                            onSave(
                                PaymentEntity(
                                    name = name,
                                    amount_cents = cents,
                                    frequency = recurrence,
                                    day_of_month = dueDay,
                                    next_date = nextDate,
                                    is_active = 1,
                                    isAutoWithdraw = isAutoWithdraw,
                                    interval_days = intervalDays,
                                )
                            )
                        }
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = "Save payment button" }
            )
        }
    }
}

private fun String.usesMonthlyAnchor(): Boolean {
    return lowercase().replace(" ", "").replace("-", "") in setOf("semimonthly", "monthly", "bimonthly", "quarterly", "semiannual", "annual", "yearly")
}
