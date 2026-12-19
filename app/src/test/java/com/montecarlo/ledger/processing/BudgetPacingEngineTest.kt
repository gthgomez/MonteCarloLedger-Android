package com.montecarlo.ledger.processing

import com.montecarlo.ledger.data.TransactionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class BudgetPacingEngineTest {

    private val today = LocalDate.of(2026, 7, 31)

    @Test
    fun clampedRunwayDays_neverReturnsNegativeDays() {
        assertEquals(0, BudgetPacingEngine.clampedRunwayDays(-5_000L, 1_000L))
    }

    @Test
    fun clampedRunwayDays_capsAtNinetyDays() {
        assertEquals(90, BudgetPacingEngine.clampedRunwayDays(500_000L, 1_000L))
    }

    @Test
    fun zeroVelocityCannotTurnAShortfallIntoNinetyDaysOfRunway() {
        assertEquals(90, BudgetPacingEngine.clampedRunwayDays(5_000L, 0L))
        for (cash in listOf(-5_000L, 0L)) {
            assertEquals(0, BudgetPacingEngine.clampedRunwayDays(cash, 0L))
            val result = BudgetPacingEngine.calculatePacing(cash, 1, emptyList(), today)
            assertEquals(0.0, result.runwayDays, 0.0)
            assertEquals(PacingStatus.CRITICAL, result.pacingStatus)
        }
        val high = BudgetPacingEngine.calculatePacing(Long.MAX_VALUE, 1, emptyList(), today)
        assertEquals(PacingStatus.ON_TRACK, high.pacingStatus)
    }

    @Test
    fun calculatePacing_returnsOnTrackWhenActualVelocityIsBelowTarget() {
        // Safe to spend: $1,400 (140,000 cents) over 14 days => Target velocity: $100/day (10,000 cents/day)
        // Spending in last 7 days: $560 (56,000 cents) => Actual velocity: $80/day (8,000 cents/day)
        val transactions = listOf(
            TransactionEntity(1, "Groceries", -56_000, today.minusDays(2).toString(), "expense")
        )

        val result = BudgetPacingEngine.calculatePacing(
            safeToSpendCents = 140_000L,
            daysToPayday = 14,
            transactions = transactions,
            today = today,
        )

        assertEquals(10_000L, result.targetDailyVelocityCents)
        assertEquals(8_000L, result.actualDailyVelocityCents)
        assertEquals(PacingStatus.ON_TRACK, result.pacingStatus)
    }

    @Test
    fun calculatePacing_returnsWarningWhenActualVelocityExceeds15PercentOverTarget() {
        // Safe to spend: $1,400 over 14 days => Target velocity: $100/day (10,000 cents/day)
        // Spending in last 7 days: $840 (84,000 cents) => Actual velocity: $120/day (12,000 cents/day, 20% over target)
        val transactions = listOf(
            TransactionEntity(1, "Shopping", -84_000, today.minusDays(1).toString(), "expense")
        )

        val result = BudgetPacingEngine.calculatePacing(
            safeToSpendCents = 140_000L,
            daysToPayday = 14,
            transactions = transactions,
            today = today,
        )

        assertEquals(10_000L, result.targetDailyVelocityCents)
        assertEquals(12_000L, result.actualDailyVelocityCents)
        assertEquals(PacingStatus.WARNING, result.pacingStatus)
    }

    @Test
    fun calculatePacing_returnsCriticalWhenActualVelocityExceeds40PercentOverTarget() {
        // Target velocity: $100/day
        // Spending in last 7 days: $1,050 (105,000 cents) => Actual velocity: $150/day (50% over target)
        val transactions = listOf(
            TransactionEntity(1, "Dining", -105_000, today.minusDays(3).toString(), "expense")
        )

        val result = BudgetPacingEngine.calculatePacing(
            safeToSpendCents = 140_000L,
            daysToPayday = 14,
            transactions = transactions,
            today = today,
        )

        assertEquals(15_000L, result.actualDailyVelocityCents)
        assertEquals(PacingStatus.CRITICAL, result.pacingStatus)
    }

    @Test
    fun calculatePacing_returnsCriticalWhenSafeToSpendIsZeroOrNegative() {
        val result = BudgetPacingEngine.calculatePacing(
            safeToSpendCents = -5_000L,
            daysToPayday = 10,
            transactions = emptyList(),
            today = today,
        )

        assertEquals(PacingStatus.CRITICAL, result.pacingStatus)
    }

    @Test
    fun calculatePacing_returnsCriticalWhenRunwayIsLessThan7Days() {
        // Safe to spend: $200 (20,000 cents) over 14 days => Target velocity: $14.28/day
        // Spending in last 7 days: $350 (35,000 cents) => Actual velocity: $50/day (5,000 cents/day)
        // Runway: 20,000 / 5,000 = 4 days (< 7 days)
        val transactions = listOf(
            TransactionEntity(1, "Impulse", -35_000, today.minusDays(1).toString(), "expense")
        )

        val result = BudgetPacingEngine.calculatePacing(
            safeToSpendCents = 20_000L,
            daysToPayday = 14,
            transactions = transactions,
            today = today,
        )

        assertTrue(result.runwayDays < 7.0)
        assertEquals(PacingStatus.CRITICAL, result.pacingStatus)
    }

    @Test
    fun calculatePacing_last7DaysWindowIsSevenCalendarDays() {
        val inside = TransactionEntity(1, "In window", -7_000, today.minusDays(6).toString(), "expense")
        val outside = TransactionEntity(2, "Too old", -70_000, today.minusDays(7).toString(), "expense")

        val result = BudgetPacingEngine.calculatePacing(
            safeToSpendCents = 140_000L,
            daysToPayday = 14,
            transactions = listOf(inside, outside),
            today = today,
        )

        assertEquals(7_000L, result.spendingLast7DaysCents)
        assertEquals(1_000L, result.actualDailyVelocityCents)
        assertEquals(PacingStatus.ON_TRACK, result.pacingStatus)
    }
}
