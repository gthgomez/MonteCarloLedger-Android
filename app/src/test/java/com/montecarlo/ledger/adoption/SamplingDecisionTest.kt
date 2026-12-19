package com.montecarlo.ledger.adoption

import com.montecarlo.ledger.contract.ContractEvent
import com.montecarlo.ledger.contract.ContractRunner
import com.montecarlo.ledger.contract.ContractScenario
import com.montecarlo.ledger.contract.ContractSimulation
import com.montecarlo.ledger.contract.ContractSimulationParams
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SamplingDecisionTest {
    private val start = LocalDate.of(2027, 2, 1)
    private val purchase = ContractEvent("posted", "Zulu", start.plusDays(1), -5500, "expense", null, 0)
    private val debt = purchase.copy(id = "debt", name = "Alpha", amountCents = -3000, inputIndex = 1)
    private val params = ContractSimulationParams(
        runs = 500, expenseVariationMin = -10, expenseVariationMax = 10,
        surpriseProbabilityPpm = 500_000, surpriseAmountMin = 900, surpriseAmountMax = 1400,
    )

    @Test
    fun mcF10HistoricalControlAndRenameInvarianceAcrossOneHundredSeeds() {
        val previous = compareBy<ContractEvent> { it.name }
        var historicalFlips = 0
        val estimates = (0L..99L).map { seed ->
            val scenario = ContractScenario(
                "mc-f10", start, 13_850, 90, listOf(purchase, debt), emptyList(),
                params.copy(seed = seed), productEventOrder = productEventOrder,
            )
            val renamed = scenario.copy(events = listOf(debt.copy(name = "Zulu Z", inputIndex = 0), purchase.copy(inputIndex = 1)))
            val risk = requireNotNull(ContractRunner.run(scenario).risk)
            assertEquals(risk, ContractRunner.run(renamed).risk)
            assertTrue(risk.samplingCaution)
            val old = requireNotNull(ContractRunner.run(renamed.copy(productEventOrder = previous)).risk)
            if ((old.safeToSpendCents > 0L) != (risk.safeToSpendCents > 0L)) historicalFlips++
            risk.safeToSpendCents
        }
        assertEquals(13, historicalFlips)
        assertEquals(-282L, estimates.min())
        assertEquals(212L, estimates.max())
        assertEquals(45, estimates.count { it > 0L })
    }

    @Test
    fun confidenceBoundaryIncludesExactReserveAndSparseSamples() {
        val target = params.copy(reserveCents = 20_000)
        // p10 is rank 50, lower confidence bound rank 20. Rank 20 must exceed reserve.
        for (offset in -1L..1L) {
            val troughs = LongArray(500) { if (it < 20) 20_000 + offset else 30_000L }
            assertEquals(offset <= 0L, ContractSimulation.samplingCaution(troughs, target))
        }
        assertTrue(ContractSimulation.samplingCaution(LongArray(100) { 30_000L }, target.copy(runs = 100)))
        assertFalse(ContractSimulation.samplingCaution(LongArray(500) { 30_000L }, target))
    }
}
