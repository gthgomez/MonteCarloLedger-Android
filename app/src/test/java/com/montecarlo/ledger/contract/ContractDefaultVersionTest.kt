package com.montecarlo.ledger.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * MCD-0027: a version-less scenario must evaluate as the latest released contract version on
 * every engine. A malformed or unknown version must still fail validation.
 */
class ContractDefaultVersionTest {

    private fun versionlessScenario() = """
        {
          "scenario_id": "versionless-probe",
          "as_of": "2026-11-09",
          "starting_balance_cents": 0,
          "horizon_days": 1,
          "events": []
        }
    """.trimIndent()

    @Test
    fun versionlessScenarioEvaluatesAsLatestReleasedVersion() {
        val scenario = ContractScenarioParser.parse(versionlessScenario())
        val result = ContractRunner.run(scenario)
        assertEquals("3.0", result.contractVersion)
    }

    @Test
    fun unsupportedVersionIsStillRejected() {
        val fromFuture = versionlessScenario().replace(
            "\"scenario_id\"",
            "\"contract_version\": \"4.0\", \"scenario_id\"",
        )
        assertThrows(ContractException::class.java) {
            ContractScenarioParser.parse(fromFuture)
        }
    }

    @Test
    fun explicitlyMalformedVersionIsRejectedNotDefaulted() {
        // P1: only an ABSENT key takes the default. A present wrong-typed value must fail, or a
        // caller-supplied null or number would silently opt the caller into the latest model.
        val malformedValues = listOf("null", "3.0", "2.0", "2", "true", "{}", "[]", "\"3.1\"")
        for (value in malformedValues) {
            assertThrows(
                "contract_version=$value must be rejected",
                ContractException::class.java,
            ) {
                ContractScenarioParser.parse(
                    versionlessScenario().replace(
                        "\"scenario_id\"",
                        "\"contract_version\": $value, \"scenario_id\"",
                    )
                )
            }
        }
    }

    @Test
    fun explicitlyDeclaredVersionIsStillHonoured() {
        val v10 = versionlessScenario().replace(
            "\"scenario_id\"",
            "\"contract_version\": \"1.0\", \"scenario_id\"",
        )
        val result = ContractRunner.run(ContractScenarioParser.parse(v10))
        assertEquals("1.0", result.contractVersion)
    }
}
