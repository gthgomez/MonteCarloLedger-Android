package com.montecarlo.ledger.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.montecarlo.ledger.AppTheme
import com.montecarlo.ledger.AppUiState
import com.montecarlo.ledger.CanonicalForecastStatus
import com.montecarlo.ledger.DashboardConfig
import com.montecarlo.ledger.DashboardWidget
import com.montecarlo.ledger.data.OnboardingProgress
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DashboardScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun forecastHelpExplainsSimulatedLowsAndUnverifiedProbability() {
        composeRule.setContent {
            AppTheme {
                MonteCarloCard(AppUiState(
                    canonicalForecastStatus = CanonicalForecastStatus.Live,
                    probabilityNegativePct = 12.5,
                ))
            }
        }
        composeRule.onAllNodesWithText("of simulations went below zero", substring = true).assertCountEquals(1)
        composeRule.onNodeWithContentDescription("How this works").performClick()
        composeRule.onAllNodesWithText("lowest balance in each simulation", substring = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("Results can fall outside this range", substring = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("90-day estimate remains unverified", substring = true).assertCountEquals(1)
    }

    @Test
    fun balanceCard_showsReconciledBankBalanceAndForecastSeed() {
        composeRule.setContent {
            AppTheme {
                DashboardContent(
                    uiState = AppUiState(
                        bankBalanceCents = 12_345,
                        ledgerBalanceCents = 11_900,
                        isBalanceReconciled = true,
                        safeToSpendCents = 9_000,
                        totalInflowCents = 24_000,
                        upcomingBills = listOf("Rent (Apr 30)"),
                        nextPaydayLabel = "Next: Apr 25 (5d)",
                        upcomingBillBurdenCents = 2_500,
                        dashboardConfig = DashboardConfig(visibleWidgets = setOf(DashboardWidget.Balance)),
                    ),
                    mismatch = false,
                    details = null,
                    onboardingProgress = OnboardingProgress(
                        firstIncomeCompleted = true,
                        firstBillCompleted = true,
                        firstGoalCompleted = true,
                        reconciliationCompleted = true,
                    ),
                    onDismissMismatch = {},
                    onConfirmMismatch = {},
                    onAddIncome = {},
                    onAddPayment = {},
                    onAddTransaction = {},
                    forcedWidthClass = WindowWidthClass.Compact,
                )
            }
        }

        composeRule.onNodeWithTag(DashboardTestTags.BALANCE_CARD).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("\$123.45").assertCountEquals(1)
        composeRule.onAllNodesWithText("App total").assertCountEquals(1)
        composeRule.onAllNodesWithText("\$119.00").assertCountEquals(1)
        composeRule.onAllNodesWithText("Starting point").assertCountEquals(1)
        composeRule.onAllNodesWithText("This is the bank balance you confirmed.").assertCountEquals(1)
        composeRule.onNodeWithContentDescription("How to read these numbers").performClick()
        composeRule.onNodeWithText("What your bank says you have right now. Update this after each paycheck or large purchase.").assertIsDisplayed()
        composeRule.onNodeWithText("The total of recorded transactions, including future-dated entries.").assertIsDisplayed()
        composeRule.onNodeWithText("A current forecast starts from confirmed bank cash or cash recorded through today. Future transactions enter on their recorded dates.").assertIsDisplayed()
        composeRule.onAllNodesWithText("Scheduled bills and debt payments: \$25.00").assertCountEquals(1)
        composeRule.onAllNodesWithText("Spending estimate \$90.00").assertCountEquals(1)
    }

    @Test
    fun balanceCard_showsUnconfirmedBankBalanceAndLedgerSeed() {
        composeRule.setContent {
            AppTheme {
                DashboardContent(
                    uiState = AppUiState(
                        bankBalanceCents = 12_345,
                        ledgerBalanceCents = 11_900,
                        isBalanceReconciled = false,
                        safeToSpendCents = 7_500,
                        totalInflowCents = 24_000,
                        upcomingBills = listOf("Rent (Apr 30)"),
                        nextPaydayLabel = "Next: Apr 25 (5d)",
                        upcomingBillBurdenCents = 0,
                        dashboardConfig = DashboardConfig(visibleWidgets = setOf(DashboardWidget.Balance)),
                    ),
                    mismatch = false,
                    details = null,
                    onboardingProgress = OnboardingProgress(
                        reconciliationCompleted = true,
                        firstIncomeCompleted = true,
                        firstBillCompleted = true,
                        firstGoalCompleted = true,
                    ),
                    onDismissMismatch = {},
                    onConfirmMismatch = {},
                    onAddIncome = {},
                    onAddPayment = {},
                    onAddTransaction = {},
                    forcedWidthClass = WindowWidthClass.Compact,
                )
            }
        }

        // The compact dashboard is a LazyColumn, so only the cards inside the viewport are
        // composed: the balance card and the setup-complete card (the card that owns the
        // provisional safe-to-spend figure) never fit on one phone-sized viewport. Each group of
        // assertions therefore scrolls the lazy container to the card that owns it and counts
        // inside that card, exactly like completedSetup_showsMonitoringModeFinishCard. The
        // balance card is still rendered unreconciled, so its content is unchanged.
        val dashboardScroller = composeRule.onNode(hasScrollAction())

        dashboardScroller.performScrollToNode(hasTestTag(DashboardTestTags.BALANCE_CARD))
        composeRule.onNodeWithTag(DashboardTestTags.BALANCE_CARD).assertIsDisplayed()
        composeRule.onAllNodes(
            hasText("Bank balance not confirmed") and hasAnyAncestor(hasTestTag(DashboardTestTags.BALANCE_CARD))
        ).assertCountEquals(1)
        composeRule.onAllNodes(
            hasText("\$123.45") and hasAnyAncestor(hasTestTag(DashboardTestTags.BALANCE_CARD))
        ).assertCountEquals(1)
        composeRule.onAllNodes(
            hasText("Forecasts without a confirmed bank balance start with cash recorded through today.") and
                hasAnyAncestor(hasTestTag(DashboardTestTags.BALANCE_CARD))
        ).assertCountEquals(1)
        composeRule.onAllNodes(
            hasText("App total") and hasAnyAncestor(hasTestTag(DashboardTestTags.BALANCE_CARD))
        ).assertCountEquals(1)
        composeRule.onNodeWithText("\$119.00").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodes(
            hasText("Starting point") and hasAnyAncestor(hasTestTag(DashboardTestTags.BALANCE_CARD))
        ).assertCountEquals(1)

        dashboardScroller.performScrollToNode(hasText("Provisional estimate"))
        composeRule.onAllNodesWithText("Provisional estimate").assertCountEquals(1)
        composeRule.onAllNodesWithText("\$75.00").assertCountEquals(1)
    }

    @Test
    fun balanceCardWithheldForecastHasNoSpendingAmountOrSeedSource() {
        composeRule.setContent {
            AppTheme {
                BalanceCard(
                    reconciled = true,
                    bankBalanceCents = 55_000,
                    ledgerBalanceCents = 90_000,
                    uiState = AppUiState(canonicalForecastStatus = CanonicalForecastStatus.Failed),
                    showForecastCards = true,
                    onboardingProgress = OnboardingProgress(),
                    actionCenterVisible = false,
                    hazeState = null,
                    onCheckBalance = {},
                    onAddIncome = {},
                    onAddPayment = {},
                    onAddTransaction = {},
                )
            }
        }

        composeRule.onNodeWithText("Forecast unavailable.").assertIsDisplayed()
        composeRule.onAllNodesWithText("Safe to spend: \$0.00").assertCountEquals(0)
        composeRule.onAllNodesWithText("Spending estimate \$0.00").assertCountEquals(0)
        composeRule.onAllNodesWithText("Financial Runway").assertCountEquals(0)
        composeRule.onNode(
            hasTestTag(DashboardTestTags.BALANCE_CARD) and SemanticsMatcher("withheld forecast announcement") {
                val description = it.config[SemanticsProperties.StateDescription]
                description.contains("Forecast unavailable.") && !description.contains("Safe to spend") &&
                    !description.contains("Spending estimate")
            }
        ).assertIsDisplayed()
    }

    @Test
    fun reconciliationDialog_showsMismatchDetailsAndActions() {
        composeRule.setContent {
            AppTheme {
                DashboardContent(
                    uiState = AppUiState(
                        bankBalanceCents = 5_000,
                        ledgerBalanceCents = 7_000,
                        isBalanceReconciled = true,
                        safeToSpendCents = 1_000,
                    ),
                    mismatch = true,
                    details = 7_000L to 5_000L,
                    onboardingProgress = OnboardingProgress(
                        firstIncomeCompleted = true,
                        firstBillCompleted = true,
                        firstGoalCompleted = true,
                        reconciliationCompleted = true,
                    ),
                    onDismissMismatch = {},
                    onConfirmMismatch = {},
                    onAddIncome = {},
                    onAddPayment = {},
                    onAddTransaction = {},
                )
            }
        }

        composeRule.onNodeWithTag(DashboardTestTags.RECONCILIATION_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Your bank balance needs a review").assertIsDisplayed()
        composeRule.onNodeWithText("App balance: \$70.00").assertIsDisplayed()
        composeRule.onNodeWithText("Saved bank balance: \$50.00").assertIsDisplayed()
        composeRule.onNodeWithText("The app is using your saved bank balance as the starting point for forecasts. If the app balance is the correct number, use it to update the saved balance.").assertIsDisplayed()
        composeRule.onNodeWithText("Use App Balance").assertIsDisplayed()
        composeRule.onNodeWithText("Review Later").assertIsDisplayed()
    }

    @Test
    fun reconciliationDialog_fixItButtonConfirmsAndDismissesTheDialog() {
        composeRule.setContent {
            AppTheme {
                var mismatch by remember { mutableStateOf(true) }
                var details by remember { mutableStateOf<Pair<Long, Long>?>(7_000L to 5_000L) }
                DashboardContent(
                    uiState = AppUiState(
                        bankBalanceCents = 5_000,
                        ledgerBalanceCents = 7_000,
                        isBalanceReconciled = true,
                        safeToSpendCents = 1_000,
                    ),
                    mismatch = mismatch,
                    details = details,
                    onboardingProgress = OnboardingProgress(
                        firstIncomeCompleted = true,
                        firstBillCompleted = true,
                        firstGoalCompleted = true,
                        reconciliationCompleted = true,
                    ),
                    onDismissMismatch = {
                        mismatch = false
                        details = null
                    },
                    onConfirmMismatch = {
                        mismatch = false
                        details = null
                    },
                    onAddIncome = {},
                    onAddPayment = {},
                    onAddTransaction = {},
                )
            }
        }

        composeRule.onNodeWithText("Use App Balance").performClick()
        composeRule.onAllNodesWithText("Your bank balance needs a review").assertCountEquals(0)
        composeRule.onAllNodesWithText("Use App Balance").assertCountEquals(0)
    }

    @Test
    fun emptyDashboard_showsFirstRunGuidance() {
        composeRule.setContent {
            AppTheme {
                DashboardContent(
                    uiState = AppUiState(),
                    mismatch = false,
                    details = null,
                    onboardingProgress = OnboardingProgress(),
                    onDismissMismatch = {},
                    onConfirmMismatch = {},
                    onAddIncome = {},
                    onAddPayment = {},
                    onAddTransaction = {},
                )
            }
        }

        composeRule.onAllNodesWithTag(DashboardTestTags.BALANCE_CARD).assertCountEquals(0)
        composeRule.onNodeWithText("Step 1 of 4").assertIsDisplayed()
        composeRule.onNodeWithText("What does your bank account say right now?").assertIsDisplayed()
        composeRule.onNodeWithText("Enter your current bank balance. This grounds every number — the forecast starts from your real balance, not zero.").assertIsDisplayed()
        composeRule.onNodeWithText("Enter bank balance").assertIsDisplayed()
    }

    @Test
    fun partialSetup_showsForecastCardsWithIncomeOrBills() {
        composeRule.setContent {
            AppTheme {
                DashboardContent(
                    uiState = AppUiState(
                        totalInflowCents = 24_000,
                        dashboardConfig = DashboardConfig(
                            visibleWidgets = setOf(DashboardWidget.PlanAhead)
                        ),
                    ),
                    mismatch = false,
                    details = null,
                    onboardingProgress = OnboardingProgress(
                        reconciliationCompleted = true,
                        firstIncomeCompleted = true,
                    ),
                    onDismissMismatch = {},
                    onConfirmMismatch = {},
                    onAddIncome = {},
                    onAddPayment = {},
                    onAddTransaction = {},
                )
            }
        }

        composeRule.onNodeWithText("Step 3 of 4").assertIsDisplayed()
        composeRule.onAllNodesWithText("Add your first bill").assertCountEquals(2)
        composeRule.onNodeWithText("Add rent, a subscription, or any regular payment. More bills can be added any time.").assertIsDisplayed()
        composeRule.onNodeWithText("Until next payday").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Upcoming Bills").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun expandedLayout_doesNotDuplicateTheBalanceCardDuringOnboarding() {
        composeRule.setContent {
            AppTheme {
                DashboardContent(
                    uiState = AppUiState(
                        totalInflowCents = 24_000,
                        dashboardConfig = DashboardConfig(visibleWidgets = emptySet()),
                    ),
                    mismatch = false,
                    details = null,
                    onboardingProgress = OnboardingProgress(
                        reconciliationCompleted = true,
                        firstIncomeCompleted = true,
                    ),
                    onDismissMismatch = {},
                    onConfirmMismatch = {},
                    onAddIncome = {},
                    onAddPayment = {},
                    onAddTransaction = {},
                    forcedWidthClass = WindowWidthClass.Expanded,
                )
            }
        }

        composeRule.onNodeWithText("Step 3 of 4").assertIsDisplayed()
        composeRule.onAllNodesWithText("Add your first bill").assertCountEquals(2)
        composeRule.onAllNodesWithTag(DashboardTestTags.BALANCE_CARD).assertCountEquals(0)
    }

    @Test
    fun completedSetup_showsMonitoringModeFinishCard() {
        composeRule.setContent {
            AppTheme {
                DashboardContent(
                    uiState = AppUiState(
                        bankBalanceCents = 12_345,
                        ledgerBalanceCents = 12_100,
                        isBalanceReconciled = true,
                        safeToSpendCents = 8_400,
                        totalInflowCents = 24_000,
                        upcomingBills = listOf("Rent (Apr 30)"),
                        upcomingBillBurdenCents = 2_500,
                        dashboardConfig = DashboardConfig(
                            visibleWidgets = setOf(DashboardWidget.Monitoring, DashboardWidget.Balance)
                        ),
                    ),
                    mismatch = false,
                    details = null,
                    onboardingProgress = OnboardingProgress(
                        firstIncomeCompleted = true,
                        firstBillCompleted = true,
                        firstGoalCompleted = true,
                        reconciliationCompleted = true,
                    ),
                    onDismissMismatch = {},
                    onConfirmMismatch = {},
                    onAddIncome = {},
                    onAddPayment = {},
                    onAddTransaction = {},
                    forcedWidthClass = WindowWidthClass.Compact,
                )
            }
        }

        // The compact dashboard is a LazyColumn: the monitoring card sits below the fold and is
        // not composed until it is scrolled to, so the assertions must scroll lazily.
        val dashboardScroller = composeRule.onNode(hasScrollAction())

        dashboardScroller.performScrollToNode(hasTestTag(DashboardTestTags.MONITORING_MODE_CARD))
        composeRule.onNodeWithText("Setup complete").assertIsDisplayed()
        composeRule.onNodeWithText("Tracking is on").assertIsDisplayed()
        composeRule.onNodeWithText("The app will watch your balance and forecast without the setup checklist.").assertIsDisplayed()
        // Counters are scoped to the card that owns them: a phone-sized viewport never composes
        // the balance card and the monitoring card at the same time, so a global count would be
        // viewport dependent. The per-card totals still add up to the card's full label set.
        composeRule.onAllNodes(
            hasText("Bank balance") and hasAnyAncestor(hasTestTag(DashboardTestTags.MONITORING_MODE_CARD))
        ).assertCountEquals(2)
        composeRule.onAllNodes(
            hasText("App total") and hasAnyAncestor(hasTestTag(DashboardTestTags.MONITORING_MODE_CARD))
        ).assertCountEquals(1)
        composeRule.onAllNodes(
            hasText("Starting point") and hasAnyAncestor(hasTestTag(DashboardTestTags.MONITORING_MODE_CARD))
        ).assertCountEquals(1)
        composeRule.onNode(
            hasText("Estimated cushion") and hasAnyAncestor(hasTestTag(DashboardTestTags.MONITORING_MODE_CARD))
        ).assertIsDisplayed()

        dashboardScroller.performScrollToNode(hasTestTag(DashboardTestTags.BALANCE_CARD))
        composeRule.onAllNodes(
            hasText("Bank balance") and hasAnyAncestor(hasTestTag(DashboardTestTags.BALANCE_CARD))
        ).assertCountEquals(2)
        composeRule.onAllNodes(
            hasText("App total") and hasAnyAncestor(hasTestTag(DashboardTestTags.BALANCE_CARD))
        ).assertCountEquals(1)
        composeRule.onAllNodes(
            hasText("Starting point") and hasAnyAncestor(hasTestTag(DashboardTestTags.BALANCE_CARD))
        ).assertCountEquals(1)
        composeRule.onNodeWithContentDescription("How to read these numbers").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("Log paycheck").assertCountEquals(0)
        composeRule.onAllNodesWithText("Add bill").assertCountEquals(0)
        composeRule.onAllNodesWithText("Record spending").assertCountEquals(0)
    }

    @Test
    fun onboardingCard_checkBankBalanceButtonFiresCallback() {
        var checkBalanceClicked = false

        composeRule.setContent {
            AppTheme {
                DashboardContent(
                    uiState = AppUiState(
                        bankBalanceCents = 12_345,
                        ledgerBalanceCents = 12_100,
                        isBalanceReconciled = false,
                        safeToSpendCents = 8_400,
                    ),
                    mismatch = false,
                    details = null,
                    onboardingProgress = OnboardingProgress(
                        firstIncomeCompleted = true,
                        firstBillCompleted = true,
                        firstGoalCompleted = true,
                    ),
                    onDismissMismatch = {},
                    onConfirmMismatch = {},
                    onCheckBalance = { checkBalanceClicked = true },
                    onAddIncome = {},
                    onAddPayment = {},
                    onAddTransaction = {},
                )
            }
        }

        composeRule.onNodeWithText("Enter bank balance").assertIsDisplayed().performClick()

        composeRule.runOnIdle {
            assertTrue(checkBalanceClicked)
        }
    }
}
