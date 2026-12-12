package com.montecarlo.ledger.processing

import com.montecarlo.ledger.adoption.ContractScenarioBridge
import com.montecarlo.ledger.contract.ContractEvent
import com.montecarlo.ledger.contract.ContractRunner
import com.montecarlo.ledger.contract.ContractScenario
import com.montecarlo.ledger.data.TransactionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class MonteCarloCategoryVariationTest {

    private val today = LocalDate.of(2026, 8, 21)

    private fun expense(
        description: String,
        cents: Long,
        date: String,
        category: String,
    ) = TransactionEntity(
        description = description,
        amount_cents = -cents,
        date = date,
        type = "expense",
        category = category,
    )

    @Test
    fun calibrator_derivesDistinctRangesPerCategory() {
        val txns = mutableListOf<TransactionEntity>()
        // Rent: identical every month -> flat (floor range).
        // Dining: wildly different every month -> volatile.
        val dining = listOf(10_000L, 90_000L, 30_000L, 300_000L)
        for ((idx, month) in listOf("01", "02", "03", "04").withIndex()) {
            txns += expense("Landlord", 100_000L, "2026-$month-01", category = "rent")
            txns += expense("Restaurant visit $idx", dining[idx], "2026-$month-15", category = "dining out")
        }

        val calibration = MonteCarloCalibrator.calibrate(txns, today)

        assertTrue(calibration.expenseCategoryVariation.containsKey("rent"))
        assertTrue(calibration.expenseCategoryVariation.containsKey("dining out"))
        val rentRange = calibration.expenseCategoryVariation.getValue("rent")
        val diningRange = calibration.expenseCategoryVariation.getValue("dining out")
        assertEquals(-3..3, rentRange) // flat spend clamps to the floor
        assertEquals(-40..40, diningRange) // this volatile category reaches the ceiling
    }

    @Test
    fun bothEnginesUseBothSidesOfTheLearnedBandAndLeaveOtherCategoriesAlone() {
        val history = (1..4).map { expense("Rent", 100_000L, "2026-0$it-01", "rent") }
        val learned = MonteCarloCalibrator.calibrate(history, today)
        // Isolate the category override. With $1,200 cash and a $1,000 bill, the 3% band
        // spans $170 to $230. A different category must still get the flat scalar range.
        val simulation = ContractScenarioBridge.simulationParams(learned).copy(
            expenseVariationMin = 0, expenseVariationMax = 0, surpriseProbabilityPpm = 0,
        )
        val native = MonteCarloEngine(MonteCarloParams(
            expenseCategoryVariation = learned.expenseCategoryVariation,
            surpriseProbability = 0.0,
        ))
        for (category in listOf("rent", "unmatched", null)) {
            val bill = ForecastEvent(today, "Bill", 100_000L, "bill", category = category)
            val result = native.runSimulation(120_000L, listOf(bill), today)
            val scenario = ContractScenario(
                scenarioId = "learned-band",
                asOf = today,
                startingBalanceCents = 120_000L,
                horizonDays = 90,
                events = listOf(ContractEvent(null, "Bill", today, -100_000L, "expense", null, 0, category)),
                recurrences = emptyList(),
                simulation = simulation,
            )
            val risk = requireNotNull(ContractRunner.run(scenario).risk)
            val expected = if (category == "rent") listOf(17_000L, 20_000L, 23_000L) else List(3) { 20_000L }
            assertEquals(expected, listOf(
                result.worst_10_balance_cents, result.median_balance_cents, result.best_90_balance_cents,
            ))
            assertEquals(expected, listOf(
                risk.minimumBalanceP10Cents, risk.minimumBalanceP50Cents, risk.minimumBalanceP90Cents,
            ))
        }
    }

    @Test
    fun calibrator_excludesCategoriesWithoutEnoughMonths() {
        val txns = mutableListOf<TransactionEntity>()
        for (month in listOf("01", "02", "03", "04")) {
            txns += expense("Groceries run", 8_000L, "2026-$month-05", category = "groceries")
        }
        // Only one month of pet spending: not enough history to trust.
        txns += expense("Vet bill", 20_000L, "2026-04-09", category = "pet")

        val calibration = MonteCarloCalibrator.calibrate(txns, today)

        assertTrue(calibration.expenseCategoryVariation.containsKey("groceries"))
        assertFalse(calibration.expenseCategoryVariation.containsKey("pet"))
    }

    @Test
    fun calibrator_uncategorizedSpendNeverProducesACategoryKey() {
        val txns = mutableListOf<TransactionEntity>()
        for (month in listOf("01", "02", "03", "04")) {
            txns += expense("Misc item $month", 5_000L + month.length, "2026-$month-08", category = "uncategorized")
        }

        val calibration = MonteCarloCalibrator.calibrate(txns, today)

        assertFalse(calibration.expenseCategoryVariation.containsKey("uncategorized"))
    }
}
