package com.montecarlo.ledger.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.montecarlo.ledger.AppTheme
import com.montecarlo.ledger.contract.ContractScenario
import com.montecarlo.ledger.contract.ContractSimulationParams
import com.montecarlo.ledger.scenario.PaycheckDelaySimulation
import com.montecarlo.ledger.scenario.PurchaseSimulation
import com.montecarlo.ledger.scenario.ScenarioComparisonText
import com.montecarlo.ledger.scenario.ScenarioOps
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class ScenarioWhatIfCardTest {
    @get:Rule
    val compose = createComposeRule()

    private val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    @Test
    fun validationAndComparisonErrorsArePoliteLiveRegions() {
        var error by mutableStateOf<String?>(null)
        compose.setContent {
            AppTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ScenarioWhatIfCard(
                        purchaseSimulation = null,
                        paycheckDelaySimulation = null,
                        error = error,
                        balanceConfirmed = true,
                        onPurchaseEdited = { error = null },
                        onDelayEdited = {},
                        onCheckPurchase = { _, _ -> },
                        onCheckPaycheckDelay = {},
                    )
                }
            }
        }

        val check = compose.onNodeWithText("Can I afford this?")
        check.performScrollTo().performClick()
        compose.onAllNodes(polite and hasText("Enter an amount", substring = true)).assertCountEquals(1)
        compose.onNodeWithText("Purchase amount").performScrollTo().performTextReplacement("40")
        compose.onAllNodesWithText("Enter an amount", substring = true).assertCountEquals(0)
        check.performScrollTo().performClick()
        val failure = "Forecast unavailable"
        compose.runOnIdle { error = failure }
        compose.onAllNodes(polite and hasText(failure)).assertCountEquals(1)
    }

    @Test
    fun editingDraftsRetiresTheOldResultUntilAnotherCheck() {
        val plan = ContractScenario(
            scenarioId = "draft-edits",
            asOf = LocalDate.now(),
            startingBalanceCents = 20_000L,
            horizonDays = 7,
            events = emptyList(),
            recurrences = emptyList(),
            simulation = ContractSimulationParams(runs = 10, surpriseProbabilityPpm = 0),
        )
        var purchase by mutableStateOf<PurchaseSimulation?>(null)
        var delay by mutableStateOf<PaycheckDelaySimulation?>(null)
        compose.setContent {
            AppTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ScenarioWhatIfCard(
                        purchaseSimulation = purchase,
                        paycheckDelaySimulation = delay,
                        error = null,
                        balanceConfirmed = true,
                        onPurchaseEdited = { purchase = null },
                        onDelayEdited = { delay = null },
                        onCheckPurchase = { amount, date ->
                            purchase = ScenarioOps.simulatePurchase(amount, date, plan)
                        },
                        onCheckPaycheckDelay = { delay = ScenarioOps.simulatePaycheckDelay(it, plan) },
                    )
                }
            }
        }

        val amount = compose.onNodeWithText("Purchase amount")
        amount.performTextReplacement("40")
        compose.onNodeWithText("Can I afford this?").performScrollTo().performClick()
        compose.onAllNodesWithText("This purchase fits the estimate", substring = true).assertCountEquals(1)
        val purchaseVerdict = compose.runOnIdle { ScenarioComparisonText.verdict(requireNotNull(purchase)) }
        compose.onAllNodes(polite and hasText(purchaseVerdict)).assertCountEquals(1)
        amount.performScrollTo().performTextReplacement("400")
        compose.runOnIdle { assertNull(purchase) }
        compose.onAllNodesWithText("This purchase fits the estimate", substring = true).assertCountEquals(0)
        amount.performTextReplacement("40")
        compose.onAllNodesWithText("This purchase fits the estimate", substring = true).assertCountEquals(0)

        compose.onNodeWithText("What if it's late?").performScrollTo().performClick()
        compose.onAllNodesWithText("3 day(s)").assertCountEquals(1)
        val delayVerdict = compose.runOnIdle { ScenarioComparisonText.verdict(requireNotNull(delay)) }
        compose.onAllNodes(polite and hasText(delayVerdict)).assertCountEquals(1)
        compose.onNodeWithText("Paycheck delay (days)").performScrollTo().performTextReplacement("4")
        compose.runOnIdle { assertNull(delay) }
        compose.onAllNodesWithText("3 day(s)").assertCountEquals(0)
    }
}
