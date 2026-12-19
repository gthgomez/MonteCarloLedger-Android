package com.montecarlo.ledger.scenario

import com.montecarlo.ledger.domain.PurchaseOutlook
import com.montecarlo.ledger.domain.outlook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PurchaseOutlookTest {
    private val date = LocalDate.of(2027, 1, 15)

    private fun headline(safe: Long?, low: Long) = ScenarioHeadline(
        safe, low, date, safe?.let { 0L }, date.takeIf { low < 0L },
    )

    private fun purchase(before: ScenarioHeadline, after: ScenarioHeadline) = PurchaseSimulation(
        amountCents = 4_000L,
        purchaseDate = date,
        baseline = before,
        withPurchase = after,
        change = ScenarioHeadlineDelta(
            after.safeToSpendCents?.let { end -> before.safeToSpendCents?.let { start -> end - start } },
            after.projectedLowPointCents - before.projectedLowPointCents,
            null,
            null,
        ),
    )

    @Test
    fun affordablePurchaseDecreasesHeadroomWithoutBeingARejectedPurchase() {
        val result = purchase(headline(20_000L, 20_000L), headline(16_000L, 16_000L))
        assertEquals(PurchaseOutlook.WITHIN_ESTIMATE, result.outlook())
        assertTrue(ScenarioComparisonText.verdict(result).contains("\$160.00"))
        assertEquals("-\$40.00", ScenarioComparisonText.rows(result).toMap()["Modeled margin change"])
    }

    @Test
    fun exactScheduleShortfallTakesPrecedenceAndNewFirstNegativeDayIsVisible() {
        val result = purchase(headline(4_001L, 3_999L), headline(1L, -1L))
        assertEquals(PurchaseOutlook.SCHEDULED_SHORTFALL, result.outlook())
        assertTrue(ScenarioComparisonText.verdict(result).contains("-\$0.01"))
        assertEquals("None → 2027-01-15", ScenarioComparisonText.rows(result).toMap()["First negative day"])
    }

    @Test
    fun anUnchangedDeficitIsStillAWarning() {
        val scheduled = headline(-500L, -150L)
        val estimated = headline(-500L, 100L)
        val first = purchase(scheduled, scheduled)
        val second = purchase(estimated, estimated)
        assertEquals(PurchaseOutlook.SCHEDULED_SHORTFALL, first.outlook())
        assertTrue(ScenarioComparisonText.verdict(first).contains("already runs short"))
        assertEquals(PurchaseOutlook.ESTIMATED_SHORTFALL, second.outlook())
        assertTrue(ScenarioComparisonText.verdict(second).contains("already has an estimated shortfall"))
    }

    @Test
    fun anEstimatedDeficitCanOccurEvenWhenScheduledCashIsPositive() {
        val result = purchase(headline(3_999L, 5_000L), headline(-1L, 1_000L))
        assertEquals(PurchaseOutlook.ESTIMATED_SHORTFALL, result.outlook())
        assertTrue(ScenarioComparisonText.verdict(result).contains("-\$0.01"))
    }

    @Test
    fun exactZeroInEitherEstimateLeavesNoCushion() {
        val before = headline(4_000L, 4_000L)
        assertEquals(PurchaseOutlook.NO_MARGIN, purchase(before, headline(0L, 1L)).outlook())
        assertEquals(PurchaseOutlook.NO_MARGIN, purchase(before, headline(1L, 0L)).outlook())
    }

    @Test
    fun samplingNoiseAndAReserveGapCannotApproveAPurchase() {
        val before = headline(40_000L, 50_000L)
        val sampled = purchase(before, headline(1L, 200L).copy(samplingCaution = true))
        assertEquals(PurchaseOutlook.UNCERTAIN, sampled.outlook())
        assertTrue(ScenarioComparisonText.verdict(sampled).contains("Too close"))
        val reserve = purchase(before, headline(1L, 20_000L).copy(reserveCents = 25_000L))
        assertEquals(PurchaseOutlook.RESERVE_AT_RISK, reserve.outlook())
        assertTrue(ScenarioComparisonText.verdict(reserve).contains("\$250.00 reserve"))
        val delay = PaycheckDelaySimulation(3, before, sampled.withPurchase, sampled.change)
        assertTrue(ScenarioComparisonText.verdict(delay).contains("Too close"))
        assertTrue(ScenarioComparisonText.rows(delay).toMap().containsKey("Modeled margin"))
        assertTrue(ScenarioComparisonText.verdict(delay.copy(delayed = reserve.withPurchase)).contains("\$250.00 reserve"))
    }

    @Test
    fun aMissingRiskModelCannotApproveAPurchaseOrHideAScheduledDeficit() {
        val before = headline(null, 5_000L)
        val unknown = purchase(before, headline(null, 1_000L))
        assertEquals(PurchaseOutlook.UNAVAILABLE, unknown.outlook())
        assertTrue(ScenarioComparisonText.verdict(unknown).contains("no estimate"))
        assertEquals(PurchaseOutlook.SCHEDULED_SHORTFALL, purchase(before, headline(null, -1L)).outlook())
    }
}
