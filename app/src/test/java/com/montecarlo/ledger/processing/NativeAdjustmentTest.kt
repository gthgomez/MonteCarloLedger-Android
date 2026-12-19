package com.montecarlo.ledger.processing

import com.montecarlo.ledger.data.TransactionEntity
import com.montecarlo.ledger.util.MoneyArithmeticOverflow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate

class NativeAdjustmentTest {
    private val today = LocalDate.of(2027, 2, 1)
    private val tomorrow = today.plusDays(1)

    private fun correction(cents: Long) = CashForecastTiming.nativeEvents(
        listOf(TransactionEntity(1, "Correction", cents, tomorrow.toString(), "adjustment")),
        today.plusDays(90),
    ).single()

    @Test
    fun correctionsKeepTheirSignWithoutCreatingAPaydayOrHidingAnEarlierBill() {
        val credit = correction(50_000L)
        val debit = correction(-5_000L).copy(date = tomorrow.plusDays(1))
        val events = listOf(credit, debit, ForecastEvent(tomorrow, "Rent", 25_000L, "bill"))
        assertEquals("adjustment", credit.type)
        assertEquals(-5_000L, debit.amount_cents)
        val forecast = ForecastEngine.calculateForecastSummary(10_000L, events, today)
        assertEquals(tomorrow, forecast.firstNegativeDate)
        assertEquals(-15_000L, forecast.projectedLowPointCents)
        assertEquals(30_000L, forecast.endingBalanceCents)
        val window = ForecastEngine.buildCashFlowWindows(10_000L, events, today, 7).single()
        assertEquals(0L, window.incomeCents)
        assertEquals(25_000L, window.billCents)
        assertEquals(45_000L, window.adjustmentCents)
        assertEquals(30_000L, window.endingBalanceCents)
        assertEquals(15_000L, window.shortfallCents)
        assertEquals(0L, ForecastEngine.calculateIncomeContribution(10_000L, listOf(credit, debit)))
    }

    @Test
    fun correctionsNeverConsumeVariationAndCannotMoveAheadOfScheduledOutflows() {
        val credit = correction(50_000L).copy(category = "special")
        val debit = correction(-50_000L).copy(description = "Reversal", category = "special")
        val rent = ForecastEvent(tomorrow, "Rent", 25_000L, "bill")
        for (daily in listOf(false, true)) {
            val engine = MonteCarloEngine(MonteCarloParams(
                runs = 200, seed = 7, expenseVariationMin = -10, expenseVariationMax = 10,
                expenseCategoryVariation = mapOf("special" to 100..100),
                surpriseProbability = 0.0, includeDailyPercentiles = daily,
            ))
            val before = engine.runSimulation(10_000L, listOf(rent), today)
            val credited = engine.runSimulation(10_000L, listOf(credit, rent), today)
            assertEquals(200, credited.negative_runs)
            assertEquals(before.worst_10_ending_balance_cents + 50_000L, credited.worst_10_ending_balance_cents)
            val delayedBill = rent.copy(date = tomorrow.plusDays(2))
            val baseline = engine.runSimulation(10_000L, listOf(delayedBill), today)
            val paired = engine.runSimulation(10_000L, listOf(credit, debit, delayedBill), today)
            // The corrections cancel at close, but the debit comes first and dips to -$400.
            assertEquals(-40_000L, paired.worst_10_balance_cents)
            assertEquals(-40_000L, paired.median_balance_cents)
            assertEquals(-40_000L, paired.best_90_balance_cents)
            assertEquals(tomorrow.toString(), paired.most_common_first_negative_date)
            assertEquals(tomorrow.toString(), paired.negative_window_start)
            assertEquals(tomorrow.toString(), paired.negative_window_end)
            assertEquals(baseline.dailyPercentiles, paired.dailyPercentiles)
            assertEquals(baseline.worst_10_ending_balance_cents, paired.worst_10_ending_balance_cents)
            assertEquals(baseline.median_ending_balance_cents, paired.median_ending_balance_cents)
            assertEquals(baseline.best_90_ending_balance_cents, paired.best_90_ending_balance_cents)
            // A smaller offsetting pair never controls the trough. All results must match.
            val smallPair = listOf(credit.copy(amount_cents = 100L), debit.copy(amount_cents = -100L), delayedBill)
            assertEquals(baseline, engine.runSimulation(10_000L, smallPair, today))
        }
    }

    @Test
    fun correctionOverflowStillFailsClosed() {
        assertThrows(MoneyArithmeticOverflow::class.java) {
            ForecastEngine.calculateSafeToSpend(Long.MAX_VALUE, listOf(correction(1L)))
        }
        assertThrows(MoneyArithmeticOverflow::class.java) {
            ForecastEngine.calculateSafeToSpend(Long.MIN_VALUE, listOf(correction(-1L)))
        }
    }

    @Test
    fun debtGuardAddsACreditInsteadOfSubtractingIt() {
        val debt = DebtItem(1, "Loan", 1_000L, 0, 1_000L, 3)
        val result = DebtPayoffEngine.runSimulation(
            listOf(debt), 100L, PayoffStrategy.SNOWBALL, 500L,
            listOf(ForecastEvent(tomorrow, "Credit", 10_000L, "adjustment")), today,
        )
        assertFalse(result.causesOverdraft)
    }
}
