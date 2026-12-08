package com.montecarlo.ledger.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.montecarlo.ledger.AppTheme
import com.montecarlo.ledger.data.PaymentEntity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditPaymentScheduleTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun renameKeepsTheQuarterlyAnchorWhenTheDisplayedDateWasClamped() {
        val original = PaymentEntity(
            id = 1,
            name = "Original bill",
            amount_cents = 5_000L,
            frequency = "Quarterly",
            day_of_month = 31,
            next_date = "2026-04-30",
        )
        var submitted: PaymentEntity? = null
        composeRule.setContent {
            AppTheme {
                EditPaymentScreen(
                    payment = original,
                    onSave = { submitted = it },
                    onDelete = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("Original bill").performTextReplacement("Renamed bill")
        composeRule.onNodeWithText("Save").performScrollTo().performClick()

        composeRule.runOnIdle {
            assertEquals(original.copy(name = "Renamed bill"), submitted)
        }
    }
}
