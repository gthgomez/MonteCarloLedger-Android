package com.montecarlo.ledger.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate

class ContractAdjustmentTest {
    private val scenario = """
        {
          "scenario_id": "correction-before-bill", "as_of": "2027-02-01",
          "starting_balance_cents": 10000, "horizon_days": 7,
          "events": [
            {"date":"2027-02-02", "type":"adjustment", "amount_cents":50000},
            {"date":"2027-02-03", "type":"expense", "amount_cents":-20000}
          ],
          "simulation": {
            "runs":200, "seed":7, "expense_variation_min":-10, "expense_variation_max":10,
            "surprise_probability_ppm":0
          }
        }
    """.trimIndent()

    @Test
    fun missingAndExplicitVersionThreeKeepACreditWhileTheBillStillVaries() {
        val current = ContractRunner.run(scenario)
        assertEquals(current, ContractRunner.run(scenario.replaceFirst("{", """{"contract_version":"3.0",""")))
        val risk = requireNotNull(current.risk)
        assertEquals(10_000L, risk.safeToSpendCents)
        assertEquals(0L, risk.negativeBalanceProbabilityPpm)
        assertEquals(38_200L, risk.endingBalanceP10Cents)
        assertEquals(41_800L, risk.endingBalanceP90Cents)
    }

    @Test
    fun explicitlyOlderVersionsKeepTheHistoricalClampAndDraw() {
        for (version in listOf("1.0", "1.1", "1.2", "2.0")) {
            val result = ContractRunner.run(scenario.replaceFirst("{", """{"contract_version":"$version","""))
            assertEquals(version, result.contractVersion)
            val risk = requireNotNull(result.risk)
            assertEquals(-11_600L, risk.safeToSpendCents)
            assertEquals(1_000_000L, risk.negativeBalanceProbabilityPpm)
            assertEquals(-8_200L, risk.endingBalanceP90Cents)
        }
    }

    @Test
    fun signedCorrectionsIgnoreCategoryAndPreserveAllLaterDraws() {
        val start = LocalDate.of(2027, 2, 1)
        val bill = ContractEvent(null, "Bill", start.plusDays(3), -15_000L, "expense", null, 0, "bills")
        val base = ContractScenario(
            "draws", start, 25_000L, 30, listOf(bill), emptyList(),
            ContractSimulationParams(
                runs = 200, seed = 7, expenseVariationMin = -10, expenseVariationMax = 10,
                expenseCategoryVariation = mapOf("bills" to -20..20, "corrections" to 100..100),
                surpriseProbabilityPpm = 500_000,
            ),
        )
        val credit = ContractEvent(null, "Credit", start.plusDays(1), 5_000L, "adjustment", null, 0, "corrections")
        val debit = credit.copy(name = "Debit", amountCents = -5_000L, inputIndex = 1)
        val paired = base.copy(events = listOf(credit, debit, bill.copy(inputIndex = 2)))
        // Exact cancellation before any later draw leaves every percentile, including daily paths, unchanged.
        assertEquals(ContractRunner.runWithDaily(base), ContractRunner.runWithDaily(paired))
    }

    @Test
    fun sparseOriginalIndexesCannotPutASurpriseAheadOfAnEqualPriorityCorrection() {
        val start = LocalDate.of(2027, 2, 1)
        val past = ContractEvent(null, "Past", start.minusDays(1), -10L, "expense", null, 0)
        val credit = ContractEvent(null, "Credit", start.plusDays(1), 200L, "adjustment", null, 2)
        // Seed 0 misses the first day and selects a $1 surprise on day two. Both past rows are filtered.
        fun risk(version: String, sequence: Int?) = requireNotNull(ContractRunner.run(ContractScenario(
            "sparse", start, 50L, 2,
            listOf(past, past.copy(inputIndex = 1), credit.copy(sequence = sequence)), emptyList(),
            ContractSimulationParams(
                seed = 0, runs = 1, surpriseCheckIntervalDays = 1, surpriseProbabilityPpm = 500_000,
                surpriseAmountMin = 100, surpriseAmountMax = 100,
            ),
            contractVersion = version,
        )).risk)
        val planned = risk("3.0", null)
        assertEquals(50L, planned.safeToSpendCents)
        assertEquals(0L, planned.negativeBalanceProbabilityPpm)
        assertEquals(150L, planned.endingBalanceP50Cents)
        assertEquals(-50L, risk("3.0", 2).safeToSpendCents)
        assertEquals(-50L, risk("2.0", null).safeToSpendCents)
    }

    @Test
    fun theAdjustmentRuleCannotBeOverriddenInAnEvent() {
        val field = """"type":"adjustment""""
        for (flag in listOf("fixedAmount", "fixed_amount")) {
            val json = scenario.replace(field, """$field, "$flag":false""")
            val failure = assertThrows(ContractException::class.java) { ContractScenarioParser.parse(json) }
            assertEquals(ContractErrorCode.SCHEMA_INVALID, failure.code)
        }
    }
}
