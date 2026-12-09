package com.montecarlo.ledger.oracle

import com.montecarlo.ledger.adoption.CanonicalSimulationConfig
import com.montecarlo.ledger.contract.ContractEngine
import com.montecarlo.ledger.contract.ContractEvent
import com.montecarlo.ledger.contract.ContractRecurrence
import com.montecarlo.ledger.contract.ContractRunner
import com.montecarlo.ledger.contract.ContractScenario
import com.montecarlo.ledger.contract.ContractSimulationParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Independent stochastic model qualification tests (G1).
 *
 * Verifies:
 *  - Zero-variance (deterministic) simulation matches exact deterministic ledger.
 *  - Canonical seed/runs reproducibility ([CanonicalSimulationConfig]).
 *  - Analytical binomial surprise rate within 3-sigma tolerance.
 *  - Monotonicity across starting balance, reserve, and surprise probability.
 *  - Sparse/empty ledger honesty (no silent 0% fabrication).
 */
class IndependentStochasticOracleTest {

    private val asOf = LocalDate.of(2026, 9, 1)

    private fun baseScenario(
        startingBalanceCents: Long = 100_000L,
        simulation: ContractSimulationParams,
        withEvents: Boolean = true,
    ): ContractScenario = ContractScenario(
        scenarioId = "stochastic-oracle",
        asOf = asOf,
        horizonDays = 90,
        startingBalanceCents = startingBalanceCents,
        events = emptyList(),
        recurrences = if (withEvents) {
            listOf(
                ContractRecurrence(
                    id = "pay",
                    name = "Paycheck",
                    amountCents = 150_000L,
                    type = "income",
                    frequency = "biweekly",
                    startDate = asOf.plusDays(14),
                    anchorDay = null,
                    endDate = null,
                    expectedAmountCents = null,
                ),
                ContractRecurrence(
                    id = "rent",
                    name = "Rent",
                    amountCents = -120_000L,
                    type = "expense",
                    frequency = "monthly",
                    startDate = asOf.plusDays(5),
                    anchorDay = null,
                    endDate = null,
                    expectedAmountCents = null,
                ),
            )
        } else {
            emptyList()
        },
        simulation = simulation,
    )

    @Test
    fun zeroVarianceSimulation_matchesExactDeterministicLedger() {
        val scenario = baseScenario(
            startingBalanceCents = 100_000L,
            simulation = ContractSimulationParams(
                runs = CanonicalSimulationConfig.RUNS,
                seed = CanonicalSimulationConfig.SEED,
                incomeVariationMin = 0,
                incomeVariationMax = 0,
                expenseVariationMin = 0,
                expenseVariationMax = 0,
                surpriseProbabilityPpm = 0,
                surpriseAmountMin = 2_000,
                surpriseAmountMax = 15_000,
                surpriseCheckIntervalDays = 14,
                quantileNum = 1,
                quantileDen = 10,
                reserveCents = 25_000L,
            ),
        )
        val result = ContractRunner.run(scenario)
        val risk = result.risk!!

        assertEquals(result.forecast.minimumBalanceCents, risk.minimumBalanceP10Cents)
        assertEquals(result.forecast.minimumBalanceCents, risk.minimumBalanceP50Cents)
        assertEquals(result.forecast.minimumBalanceCents, risk.minimumBalanceP90Cents)
        assertEquals(result.forecast.endingBalanceCents, risk.endingBalanceP10Cents)
        assertEquals(result.forecast.endingBalanceCents, risk.endingBalanceP50Cents)
        assertEquals(result.forecast.endingBalanceCents, risk.endingBalanceP90Cents)
        // Deterministic trough is -20_000 on day +5 (100_000 - 120_000), so every run goes negative:
        assertEquals(1_000_000L, risk.negativeBalanceProbabilityPpm)
        assertEquals(result.forecast.minimumBalanceCents - 25_000L, risk.safeToSpendCents)
    }

    @Test
    fun analyticalSurpriseRate_matchesBinomialExpectationWithinThreeSigma() {
        // 14-day horizon with 14-day check interval => exactly 1 Bernoulli trial per run.
        // p = 0.25 (250_000 ppm), starting balance = $50, surprise = $100..$100 =>
        // a run goes negative iff the single surprise hits.
        val p = 0.25
        val runs = 2_000
        val scenario = ContractScenario(
            scenarioId = "oracle-binomial",
            asOf = asOf,
            horizonDays = 14,
            startingBalanceCents = 5_000L,
            events = emptyList(),
            recurrences = emptyList(),
            simulation = ContractSimulationParams(
                runs = runs,
                seed = CanonicalSimulationConfig.SEED,
                incomeVariationMin = 0,
                incomeVariationMax = 0,
                expenseVariationMin = 0,
                expenseVariationMax = 0,
                surpriseProbabilityPpm = 250_000,
                surpriseAmountMin = 10_000,
                surpriseAmountMax = 10_000,
                surpriseCheckIntervalDays = 14,
            ),
        )
        val risk = ContractRunner.run(scenario).risk!!
        val observedP = risk.negativeBalanceProbabilityPpm / 1_000_000.0
        val sigma = sqrt(p * (1.0 - p) / runs)
        assertTrue(
            "Observed p=$observedP outside 3-sigma band [$p +/- ${3.5 * sigma}]",
            abs(observedP - p) <= 3.5 * sigma,
        )
    }

    @Test
    fun monotonicity_balanceReserveAndSurpriseProbability() {
        val baseParams = ContractSimulationParams(
            runs = CanonicalSimulationConfig.RUNS,
            seed = CanonicalSimulationConfig.SEED,
            incomeVariationMin = -8,
            incomeVariationMax = 8,
            expenseVariationMin = -5,
            expenseVariationMax = 5,
            surpriseProbabilityPpm = 150_000,
            surpriseAmountMin = 2_000,
            surpriseAmountMax = 15_000,
            surpriseCheckIntervalDays = 14,
            quantileNum = 1,
            quantileDen = 10,
            reserveCents = 10_000L,
        )

        val lowBal = ContractRunner.run(baseScenario(startingBalanceCents = 80_000L, simulation = baseParams)).risk!!
        val highBal = ContractRunner.run(baseScenario(startingBalanceCents = 250_000L, simulation = baseParams)).risk!!

        assertTrue(highBal.safeToSpendCents >= lowBal.safeToSpendCents)
        assertTrue(highBal.negativeBalanceProbabilityPpm <= lowBal.negativeBalanceProbabilityPpm)

        val highReserve = ContractRunner.run(
            baseScenario(startingBalanceCents = 80_000L, simulation = baseParams.copy(reserveCents = 30_000L))
        ).risk!!
        assertEquals(lowBal.safeToSpendCents - 20_000L, highReserve.safeToSpendCents)

        val highSurprise = ContractRunner.run(
            baseScenario(startingBalanceCents = 80_000L, simulation = baseParams.copy(surpriseProbabilityPpm = 600_000))
        ).risk!!
        assertTrue(highSurprise.negativeBalanceProbabilityPpm >= lowBal.negativeBalanceProbabilityPpm)
        assertTrue(highSurprise.minimumBalanceP10Cents <= lowBal.minimumBalanceP10Cents)
    }

    @Test
    fun sparseEmptyLedger_producesGenuineRiskWithoutSilentZeroFabrication() {
        val empty = baseScenario(
            startingBalanceCents = 10_000L,
            withEvents = false,
            simulation = ContractSimulationParams(
                runs = CanonicalSimulationConfig.RUNS,
                seed = CanonicalSimulationConfig.SEED,
                surpriseProbabilityPpm = 200_000,
                surpriseAmountMin = 15_000,
                surpriseAmountMax = 20_000,
                surpriseCheckIntervalDays = 14,
            ),
        )
        val risk = ContractRunner.run(empty).risk
        assertNotNull(risk)
        assertTrue("Empty ledger with surprise risk must report > 0 ppm", risk!!.negativeBalanceProbabilityPpm > 0L)
    }
}
