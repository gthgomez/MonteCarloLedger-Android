package com.montecarlo.ledger.oracle

import com.montecarlo.ledger.adoption.ContractScenarioBridge
import com.montecarlo.ledger.contract.ContractDebt
import com.montecarlo.ledger.contract.ContractEngine
import com.montecarlo.ledger.contract.ContractErrorCode
import com.montecarlo.ledger.contract.ContractException
import com.montecarlo.ledger.contract.ContractLiability
import com.montecarlo.ledger.contract.ContractMoney
import com.montecarlo.ledger.contract.ContractRecurrence
import com.montecarlo.ledger.contract.ContractRecurrenceExclusion
import com.montecarlo.ledger.contract.ContractRunner
import com.montecarlo.ledger.contract.ContractScenario
import com.montecarlo.ledger.data.AccountEntity
import com.montecarlo.ledger.data.BillOccurrenceEntity
import com.montecarlo.ledger.data.IncomeEntity
import com.montecarlo.ledger.data.PaymentEntity
import com.montecarlo.ledger.data.TransactionEntity
import com.montecarlo.ledger.processing.CashForecastTiming
import com.montecarlo.ledger.util.DollarParseResult
import com.montecarlo.ledger.util.MoneyArithmeticOverflow
import com.montecarlo.ledger.util.parseDollars
import com.montecarlo.ledger.util.safeAddCents
import com.montecarlo.ledger.widget.widgetCashLedgerCents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/**
 * Independent financial oracle tests for Google Play publication qualification (G1).
 *
 * Cross-checks user-visible financial computations (opening balances, recurrences,
 * month-end/leap-day clamping, overdue bills, same-day ordering, debt amortization,
 * rounding, and adverse/invalid inputs) against independent BigDecimal/hand-computed
 * reference expectations.
 */
class IndependentFinancialOracleTest {

    @Test
    fun openingBalance_excludesCreditCardAccounts_andDefersFutureCashTxns() {
        val today = LocalDate.of(2026, 6, 1)
        val accounts = listOf(
            AccountEntity(id = 1L, name = "Checking", type = "checking", balanceCents = 150_000L, isDefault = true, lastUpdated = "2026-06-01"),
            AccountEntity(id = 2L, name = "Visa", type = "credit", balanceCents = -40_000L, isDefault = false, lastUpdated = "2026-06-01"),
        )
        val txns = listOf(
            TransactionEntity(id = 1, description = "Pay", amount_cents = 200_000L, date = "2026-05-28", type = "income", account_id = 1L),
            TransactionEntity(id = 2, description = "Rent", amount_cents = -100_000L, date = "2026-05-30", type = "expense", account_id = 1L),
            TransactionEntity(id = 3, description = "Card Lunch", amount_cents = -2_500L, date = "2026-05-31", type = "expense", account_id = 2L),
            TransactionEntity(id = 4, description = "Future Bonus", amount_cents = 50_000L, date = "2026-06-10", type = "income", account_id = 1L),
        )

        val creditIds = accounts.filter { it.type == "credit" }.map { it.id }.toSet()
        val cashTxns = txns.filter { it.account_id == null || it.account_id !in creditIds }

        // Independent oracle: cash ledger sum = 200_000 - 100_000 + 50_000 = 150_000;
        // Unreconciled opening on 2026-06-01 excludes future bonus (+50_000) -> 100_000.
        assertEquals(100_000L, CashForecastTiming.opening(null, cashTxns, today))
        // Reconciled bank balance + future-dated cash transactions fails closed instead of guessing:
        val futureReconciledErr = runCatching {
            CashForecastTiming.opening(150_000L, cashTxns, today)
        }.exceptionOrNull()
        assertTrue(futureReconciledErr is IllegalArgumentException)
        // Without future-dated cash transactions, reconciled bank balance (150_000) takes precedence:
        assertEquals(150_000L, CashForecastTiming.opening(150_000L, cashTxns.filter { it.date <= today.toString() }, today))
    }

    @Test
    fun recurrenceOracle_preservesMonthEndAnchorAcrossLeapAndNonLeapFebruaries() {
        val nonLeap = ContractScenario(
            scenarioId = "oracle-month-end-2025",
            asOf = LocalDate.of(2025, 1, 31),
            horizonDays = 90,
            startingBalanceCents = 100_000L,
            events = emptyList(),
            recurrences = listOf(
                ContractRecurrence(
                    id = "rent",
                    name = "Month-end Bill",
                    amountCents = -10_000L,
                    type = "expense",
                    frequency = "monthly",
                    startDate = LocalDate.of(2025, 1, 31),
                    anchorDay = 31,
                    endDate = null,
                    expectedAmountCents = null,
                )
            ),
            simulation = null,
        )
        val nonLeapDates = ContractEngine.inWindowBaseEvents(nonLeap).map { it.date }
        // 2025-01-31 + 90 days = 2025-05-01 (exclusive), so Apr 30 is included:
        assertEquals(
            listOf(
                LocalDate.of(2025, 1, 31),
                LocalDate.of(2025, 2, 28),
                LocalDate.of(2025, 3, 31),
                LocalDate.of(2025, 4, 30),
            ),
            nonLeapDates,
        )

        val leap = nonLeap.copy(
            scenarioId = "oracle-month-end-2024",
            asOf = LocalDate.of(2024, 1, 31),
            recurrences = listOf(
                nonLeap.recurrences.first().copy(startDate = LocalDate.of(2024, 1, 31))
            ),
        )
        val leapDates = ContractEngine.inWindowBaseEvents(leap).map { it.date }
        assertEquals(
            listOf(
                LocalDate.of(2024, 1, 31),
                LocalDate.of(2024, 2, 29),
                LocalDate.of(2024, 3, 31),
            ),
            leapDates,
        )
    }

    @Test
    fun recurrenceOracle_leapDayAnnual_tracksFeb29InLeapYearAndFeb28InCommonYears() {
        val scenario = ContractScenario(
            scenarioId = "oracle-leap-annual",
            asOf = LocalDate.of(2024, 2, 29),
            horizonDays = 1500, // spans 2024..2028
            startingBalanceCents = 0L,
            events = emptyList(),
            recurrences = listOf(
                ContractRecurrence(
                    id = "annual-fee",
                    name = "Annual Fee",
                    amountCents = -5_000L,
                    type = "expense",
                    frequency = "annually",
                    startDate = LocalDate.of(2024, 2, 29),
                    anchorDay = 29,
                    endDate = null,
                    expectedAmountCents = null,
                )
            ),
            simulation = null,
        )
        val dates = ContractEngine.inWindowBaseEvents(scenario).map { it.date }
        assertEquals(
            listOf(
                LocalDate.of(2024, 2, 29),
                LocalDate.of(2025, 2, 28),
                LocalDate.of(2026, 2, 28),
                LocalDate.of(2027, 2, 28),
                LocalDate.of(2028, 2, 29),
            ),
            dates,
        )
    }

    @Test
    fun adverseCases_noIncomeOverdueBillSameDayOrderingAndOpeningNegative() {
        val asOf = LocalDate.of(2026, 7, 10)
        // Case 1: Already negative opening balance -> firstNegativeDate == asOf
        val negativeOpening = ContractScenario(
            scenarioId = "oracle-neg-open",
            asOf = asOf,
            horizonDays = 30,
            startingBalanceCents = -1_500L,
            events = emptyList(),
            recurrences = listOf(
                ContractRecurrence(
                    id = "pay",
                    name = "Paycheck",
                    amountCents = 50_000L,
                    type = "income",
                    frequency = "onetime",
                    startDate = asOf, // same day as asOf
                    anchorDay = null,
                    endDate = null,
                    expectedAmountCents = null,
                )
            ),
            simulation = null,
        )
        val negResult = ContractRunner.run(negativeOpening)
        assertEquals(asOf, negResult.forecast.firstNegativeDate)
        assertEquals(-1_500L, negResult.forecast.minimumBalanceCents)
        assertEquals(48_500L, negResult.forecast.endingBalanceCents)

        // Case 2: No-income + overdue unpaid bill occurrence via ContractScenarioBridge
        // Overdue bill from 2026-07-05 ($600) hits cash on asOf (2026-07-10), driving $500 -> -$100.
        val bridgeScenario = ContractScenarioBridge.build(
            ContractScenarioBridge.Inputs(
                startingBalanceCents = 50_000L,
                asOf = asOf,
                incomes = emptyList(),
                payments = listOf(
                    PaymentEntity(
                        id = 10,
                        name = "Electric",
                        amount_cents = 60_000L,
                        frequency = "Monthly",
                        day_of_month = 5,
                        next_date = "2026-08-05",
                    )
                ),
                billOccurrences = listOf(
                    BillOccurrenceEntity(
                        id = 100,
                        payment_id = 10,
                        due_date = "2026-07-05",
                        amount_cents = 60_000L,
                        is_paid = 0,
                        original_due_date = "2026-07-05",
                    )
                ),
                horizonDays = 90,
            )
        )
        val noIncomeResult = ContractRunner.run(bridgeScenario)
        assertEquals(asOf, noIncomeResult.forecast.firstNegativeDate)
        // Jul 10 + 90 days = Oct 8 (exclusive), so overdue + Aug 5 + Sep 5 + Oct 5 = 4 * 60_000 = 240_000
        // 50_000 - 240_000 = -190_000
        assertEquals(-190_000L, noIncomeResult.forecast.minimumBalanceCents)
        assertEquals(-190_000L, noIncomeResult.forecast.endingBalanceCents)
    }

    @Test
    fun expectedAmountCents_appliesOnlyToFirstKeptInWindowIncomeSlot() {
        val asOf = LocalDate.of(2026, 8, 1)
        val scenario = ContractScenario(
            scenarioId = "oracle-expected-income",
            asOf = asOf,
            horizonDays = 40,
            startingBalanceCents = 0L,
            events = emptyList(),
            recurrences = listOf(
                ContractRecurrence(
                    id = "inc-1",
                    name = "Variable Pay",
                    amountCents = 100_000L,
                    expectedAmountCents = 125_000L,
                    type = "income",
                    frequency = "biweekly",
                    startDate = LocalDate.of(2026, 8, 1),
                    anchorDay = null,
                    endDate = null,
                )
            ),
            simulation = null,
            contractVersion = "1.1",
            occurrenceExclusions = listOf(
                ContractRecurrenceExclusion(recurrenceId = "inc-1", date = LocalDate.of(2026, 8, 1))
            ),
        )
        val events = ContractEngine.inWindowBaseEvents(scenario)
        // Aug 1 is excluded, so Aug 15 is the first kept slot and receives expectedAmountCents (125_000),
        // while Aug 29 receives base amountCents (100_000).
        assertEquals(listOf(LocalDate.of(2026, 8, 15), LocalDate.of(2026, 8, 29)), events.map { it.date })
        assertEquals(listOf(125_000L, 100_000L), events.map { it.amountCents })
    }

    @Test
    fun debtOracle_independentBigDecimalAmortizationMatchesContractDebt() {
        // Two liabilities:
        //  L1: $1,000.00 (100_000c) @ 24.00% APR (2400 bps), revolving 3% (300 bps), floor $25 (2500c)
        //  L2: $500.00 (50_000c) @ 12.00% APR (1200 bps), installment $100 (10_000c)
        // Extra monthly payment: $50.00 (5_000c), strategy: avalanche (L1 first because 2400 > 1200)
        val l1 = ContractLiability(
            id = "l1",
            name = "Card",
            balanceCents = 100_000L,
            aprBasisPoints = 2400,
            minPaymentCents = 2_500L,
            kind = "revolving",
            minPaymentPercentBps = 300,
            minPaymentFloorCents = 2_500L,
        )
        val l2 = ContractLiability(
            id = "l2",
            name = "Loan",
            balanceCents = 50_000L,
            aprBasisPoints = 1200,
            minPaymentCents = 10_000L,
            kind = "installment",
        )
        val asOf = LocalDate.of(2026, 1, 1)
        val result = ContractDebt.amortize(
            asOf = asOf,
            liabilities = listOf(l1, l2),
            strategy = "avalanche",
            extraMonthlyPaymentCents = 5_000L,
        )
        assertFalse(result.didNotConverge)

        // Independent Month 1 hand-oracle:
        // L1 interest = roundHalfUp(100_000 * 2400 / 120_000) = 2_000c. After interest = 102_000c.
        // L1 revolving min = max(2500, roundHalfUp(102_000 * 300 / 10_000) = 3_060) = 3_060c.
        // L1 extra = +5_000c -> total payment = 8_060c, principal = 6_060c, ending = 93_940c.
        // L2 interest = roundHalfUp(50_000 * 1200 / 120_000) = 500c. After interest = 50_500c.
        // L2 installment min = 10_000c, principal = 9_500c, ending = 40_500c.
        val m1L1 = result.schedule.first { it.month == 1 && it.liabilityId == "l1" }
        val m1L2 = result.schedule.first { it.month == 1 && it.liabilityId == "l2" }
        assertEquals(2_000L, m1L1.interestCents)
        assertEquals(8_060L, m1L1.paymentCents)
        assertEquals(6_060L, m1L1.principalCents)
        assertEquals(93_940L, m1L1.endingBalanceCents)

        assertEquals(500L, m1L2.interestCents)
        assertEquals(10_000L, m1L2.paymentCents)
        assertEquals(9_500L, m1L2.principalCents)
        assertEquals(40_500L, m1L2.endingBalanceCents)

        // Conservation check across entire schedule:
        // totalPaid == initialPrincipalSum + totalInterest
        val sumPrincipal = result.schedule.sumOf { it.principalCents }
        val sumInterest = result.schedule.sumOf { it.interestCents }
        assertEquals(150_000L, sumPrincipal)
        assertEquals(result.totalInterestCents, sumInterest)
        assertEquals(150_000L + result.totalInterestCents, result.totalPaidCents)
    }

    @Test
    fun debtOracle_nonConvergingHighAprCapsAt360Months() {
        // $10,000 balance @ 36% APR ($300/mo interest) with $100/mo minimum -> never pays off.
        val debt = ContractLiability(
            id = "trap",
            name = "Trap",
            balanceCents = 1_000_000L,
            aprBasisPoints = 3600,
            minPaymentCents = 10_000L,
        )
        val result = ContractDebt.amortize(
            asOf = LocalDate.of(2026, 1, 1),
            liabilities = listOf(debt),
            strategy = "avalanche",
            extraMonthlyPaymentCents = 0L,
        )
        assertTrue(result.didNotConverge)
        assertEquals(360, result.monthsToPayoff)
    }

    @Test
    fun invalidInputsAndOverflow_failClosedWithoutSilentZeroOrWrap() {
        assertEquals(DollarParseResult.Empty, parseDollars("   "))
        assertEquals(DollarParseResult.Invalid, parseDollars("12.34.56"))
        assertEquals(DollarParseResult.Invalid, parseDollars("abc"))
        // Half-up rounding check: 10.005 -> 1001 cents
        assertEquals(DollarParseResult.Valid(1001L), parseDollars("10.005"))

        val overflowThrown = runCatching { safeAddCents(Long.MAX_VALUE, 1L) }.exceptionOrNull()
        assertTrue(overflowThrown is MoneyArithmeticOverflow)

        val negativeDebt = runCatching {
            ContractDebt.amortize(
                asOf = LocalDate.of(2026, 1, 1),
                liabilities = listOf(ContractLiability("bad", null, -1L, 0, 0L)),
                strategy = "snowball",
                extraMonthlyPaymentCents = 0L,
            )
        }.exceptionOrNull()
        assertTrue(negativeDebt is ContractException)
        assertEquals(ContractErrorCode.SCHEMA_INVALID, (negativeDebt as ContractException).code)

        // Independent BigDecimal rounding check against ContractMoney.roundHalfAway
        val expectedHalfAway = BigDecimal("5").divide(BigDecimal("2"), 0, RoundingMode.HALF_UP).longValueExact()
        assertEquals(expectedHalfAway, ContractMoney.roundHalfAway(5L, 2L))
        assertEquals(-expectedHalfAway, ContractMoney.roundHalfAway(-5L, 2L))
    }
}
