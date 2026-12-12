package com.montecarlo.ledger.adoption

import com.montecarlo.ledger.contract.ContractEngine
import com.montecarlo.ledger.contract.ContractRunner
import com.montecarlo.ledger.contract.ContractScenario
import com.montecarlo.ledger.contract.ContractSimulationParams
import com.montecarlo.ledger.data.BillOccurrenceEntity
import com.montecarlo.ledger.data.DebtEntity
import com.montecarlo.ledger.data.DebtKind
import com.montecarlo.ledger.data.IncomeEntity
import com.montecarlo.ledger.data.PaymentEntity
import com.montecarlo.ledger.data.TransactionEntity
import com.montecarlo.ledger.processing.MonteCarloCalibration
import com.montecarlo.ledger.processing.MonteCarloCalibrator
import com.montecarlo.ledger.scenario.ScenarioOps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * MC-06b: repository-style rows -> canonical [com.montecarlo.ledger.contract.ContractScenario].
 * These tests pin the bug-clearing semantics (B-05/B-07) and MCD-0014 overdue exclusion at the
 * bridge boundary.
 */
class ContractScenarioBridgeTest {

    private val asOf = LocalDate.of(2026, 1, 1)

    private fun payment(
        id: Int,
        amountCents: Long = 10_000L,
        frequency: String = "Monthly",
        dayOfMonth: Int? = null,
        nextDate: String = "2026-01-31",
    ) = PaymentEntity(
        id = id,
        name = "Rent",
        amount_cents = amountCents,
        frequency = frequency,
        day_of_month = dayOfMonth,
        next_date = nextDate,
    )

    private fun income(
        id: Int = 1,
        amountCents: Long = 100_000L,
        frequency: String = "Monthly",
        dayOfMonth: Int? = null,
        nextDate: String = "2026-01-05",
        expected: Long? = null,
    ) = IncomeEntity(
        id = id,
        name = "Paycheck",
        amount_cents = amountCents,
        frequency = frequency,
        day_of_month = dayOfMonth,
        next_date = nextDate,
        expectedAmountCents = expected,
    )

    private fun build(
        payments: List<PaymentEntity> = emptyList(),
        incomes: List<IncomeEntity> = emptyList(),
        occurrences: List<BillOccurrenceEntity> = emptyList(),
        startingBalanceCents: Long = 100_000L,
        horizonDays: Int = 90,
        simulation: ContractSimulationParams? = null,
        paymentCategories: Map<Int, String> = emptyMap(),
        debts: List<DebtEntity> = emptyList(),
        startDate: LocalDate = asOf,
        transactions: List<TransactionEntity> = emptyList(),
    ) = ContractScenarioBridge.build(
        ContractScenarioBridge.Inputs(
            startingBalanceCents = startingBalanceCents,
            asOf = startDate,
            incomes = incomes,
            payments = payments,
            billOccurrences = occurrences,
            simulation = simulation,
            horizonDays = horizonDays,
            paymentCategories = paymentCategories,
            debts = debts,
            transactions = transactions,
        )
    )

    @Test
    fun positiveAdjustmentCannotFundAnEarlierSameDayPurchase() {
        val start = LocalDate.of(2027, 2, 1)
        val day = start.plusDays(1)
        val scenario = build(
            startDate = start, startingBalanceCents = 10_000L, horizonDays = 7,
            transactions = listOf(TransactionEntity(1, "Correction", 50_000L, day.toString(), "adjustment")),
            simulation = ContractSimulationParams(runs = 10, surpriseProbabilityPpm = 0),
        )
        val comparison = ScenarioOps.simulatePurchase(25_000L, day, scenario)
        // Python and Web: $100 - $250 = -$150 before the +$500 correction, ending at $350.
        assertEquals(10_000L, comparison.baseline.safeToSpendCents)
        assertEquals(-15_000L, comparison.withPurchase.projectedLowPointCents)
        assertEquals(-15_000L, comparison.withPurchase.safeToSpendCents)
        assertEquals(1_000_000L, comparison.withPurchase.probabilityNegativePpm)
        assertEquals(day, comparison.withPurchase.firstNegativeDate)
        val modified = ScenarioOps.applyPurchase(scenario, 25_000L, day)
        assertEquals(35_000L, ContractRunner.run(modified).forecast.endingBalanceCents)
    }

    @Test
    fun futureAdjustmentsOfEitherSignFollowOrdinaryExpensesAndDebtButKeepTheirDate() {
        val day = asOf.plusDays(1).toString()
        val loan = DebtEntity(
            id = 1, name = "Loan", balanceCents = 1_000L, aprBasisPoints = 0,
            minimumPaymentCents = 1_000L, dueDayOfMonth = 2,
        )
        for (correction in listOf(800L, -800L)) {
            val scenario = build(
                payments = listOf(payment(1, amountCents = 2_000L, dayOfMonth = 2, nextDate = day)),
                incomes = listOf(income(dayOfMonth = 2, nextDate = day)),
                debts = listOf(loan),
                transactions = listOf(
                    TransactionEntity(1, "Correction", correction, day, "adjustment"),
                    TransactionEntity(2, "Purchase", -500L, day, "expense"),
                ),
                horizonDays = 7,
            )
            val events = ContractEngine.inWindowBaseEvents(scenario)
            // Same-day expenses share a rank: Loan, Purchase, Rent, then the correction.
            assertEquals(listOf(100_000L, -1_000L, -500L, -2_000L, correction), events.map { it.amountCents })
            assertTrue(events.all { it.date == asOf.plusDays(1) })
        }
    }

    @Test
    fun debtAndPostedExpenseReceiveTheSameSeededDrawsAsPythonAndWeb() {
        val start = LocalDate.of(2027, 2, 1)
        val history = listOf(
            TransactionEntity(1, "Baker", -900L, "2026-12-02", "expense"),
            TransactionEntity(2, "Cakes", -1_100L, "2027-01-02", "expense"),
        )
        val params = ContractScenarioBridge.simulationParams(MonteCarloCalibrator.calibrate(history, start))
        // Python/Web d31acc63, 500 runs, seed 42, ±10%, 500000 ppm surprises of 900..1400 cents.
        // Changing only the name swaps which expense gets each draw and the sign of safe-to-spend.
        fun forecast(name: String) = build(
            startDate = start, startingBalanceCents = 13_850L, simulation = params,
            transactions = listOf(TransactionEntity(3, "Zulu", -5_500L, "2027-02-02", "expense")),
            debts = listOf(DebtEntity(1, name, 3_000L, 0, 3_000L, 2)),
        )
        val first = forecast("Alpha")
        val last = forecast("Zulu Z")
        val risk = requireNotNull(ContractRunner.runWithDaily(first).first.risk)
        assertEquals(-29L, risk.safeToSpendCents)
        assertEquals(104_000L, risk.negativeBalanceProbabilityPpm)
        val control = requireNotNull(ContractRunner.run(last).risk)
        assertEquals(23L, control.safeToSpendCents)
        assertEquals(98_000L, control.negativeBalanceProbabilityPpm)
        assertEquals(ContractRunner.run(first).forecast, ContractRunner.run(last).forecast)
    }

    @Test
    fun expandedExpensesUseCodePointNameThenSignedCentsThenCategoryWithoutRenumbering() {
        val day = asOf.plusDays(1).toString()
        val bills = listOf(
            payment(1, 800L, dayOfMonth = 2, nextDate = day),
            payment(2, 800L, dayOfMonth = 2, nextDate = day),
            payment(3, 900L, dayOfMonth = 2, nextDate = day),
        )
        val posted = listOf(
            TransactionEntity(1, "\uD83D\uDE00", -300L, day, "expense"),
            TransactionEntity(2, "\uE000", -400L, day, "expense"),
            TransactionEntity(3, "Apple", -500L, day, "expense"),
        )
        val scenario = build(
            payments = bills, paymentCategories = mapOf(1 to "z", 2 to "a"),
            transactions = posted, horizonDays = 7,
        )
        val events = ContractEngine.inWindowBaseEvents(scenario)
        assertEquals(
            listOf("transaction-3", "payment-3", "payment-2", "payment-1", "transaction-2", "transaction-1"),
            events.map { it.id },
        )
        assertEquals(listOf(2, 5, 4, 3, 1, 0), events.map { it.inputIndex })
        // Raw contract callers retain their own input order and any explicit sequence override.
        val raw = ContractScenario("raw", asOf, 0L, 7, scenario.events, scenario.recurrences, null)
        assertEquals((0..5).toList(), ContractEngine.inWindowBaseEvents(raw).map { it.inputIndex })
        val override = scenario.events.mapIndexed { i, event -> if (i == 0) event.copy(sequence = 0) else event }
        assertEquals("transaction-1", ContractEngine.inWindowBaseEvents(scenario.copy(events = override)).first().id)
    }

    @Test
    fun productOrderSortsSameDayIncomeAndPreservesInputPositions() {
        val day = asOf.plusDays(1).toString()
        val scenario = build(
            transactions = listOf(TransactionEntity(1, "Zulu", -500L, day, "expense")),
            debts = listOf(DebtEntity(1, "Alpha", 600L, 0, 600L, 2)),
            payments = listOf(payment(1, frequency = "Custom", nextDate = day).copy(interval_days = 10)),
            incomes = listOf(
                income(1, nextDate = day).copy(name = "Zulu"),
                income(2, nextDate = day).copy(name = "Alpha"),
            ),
            horizonDays = 7,
        )
        assertEquals(listOf(0, 1, 2), scenario.events.map { it.inputIndex })
        val events = ContractEngine.inWindowBaseEvents(scenario)
        assertEquals(listOf("income-2", "income-1"), events.take(2).map { it.id })
        assertEquals(listOf(4, 3, 1, 2, 0), events.map { it.inputIndex })
    }

    @Test
    fun aLaterPositiveAdjustmentCannotMaskAnEarlierSameDayShortfall() {
        val day = asOf.plusDays(1)
        val transactions = listOf(
            TransactionEntity(1, "Zulu", 50_000L, day.toString(), "adjustment"),
            TransactionEntity(2, "Alpha", -25_000L, day.toString(), "adjustment"),
        )
        for (posted in listOf(transactions, transactions.reversed())) {
            val scenario = build(startingBalanceCents = 10_000L, transactions = posted)
            val forecast = ContractRunner.run(scenario).forecast
            assertEquals(-15_000L, forecast.minimumBalanceCents)
            assertEquals(day, forecast.firstNegativeDate)
            assertEquals(35_000L, forecast.endingBalanceCents)
        }
    }

    @Test
    fun aSurpriseIsAppendedAfterScheduledAdjustmentsOnItsDay() {
        // $1.50 - $1 on day one, then +$2 before the next $1 surprise on day two.
        val scenario = build(
            startingBalanceCents = 150L, horizonDays = 2,
            transactions = listOf(TransactionEntity(1, "Correction", 200L, asOf.plusDays(1).toString(), "adjustment")),
            simulation = ContractSimulationParams(
                runs = 10, surpriseCheckIntervalDays = 1, surpriseProbabilityPpm = 1_000_000,
                surpriseAmountMin = 100, surpriseAmountMax = 100,
            ),
        )
        val risk = requireNotNull(ContractRunner.run(scenario).risk)
        assertEquals(50L, risk.safeToSpendCents)
        assertEquals(0L, risk.negativeBalanceProbabilityPpm)
        assertEquals(150L, risk.endingBalanceP50Cents)
    }

    @Test
    fun purchaseKeepsTheBillVariableAndRespectsTheDeclaredAdjustmentRules() {
        val start = LocalDate.of(2027, 2, 1)
        val day = start.plusDays(1).toString()
        val scenario = build(
            startDate = start, startingBalanceCents = 10_000L, horizonDays = 7,
            payments = listOf(payment(1, amountCents = 5_500L, dayOfMonth = 2, nextDate = day)),
            transactions = listOf(TransactionEntity(1, "Correction", -3_000L, day, "adjustment")),
            simulation = ContractSimulationParams(
                runs = 200, seed = 7, incomeVariationMin = 0, incomeVariationMax = 0,
                expenseVariationMin = -10, expenseVariationMax = 10, surpriseProbabilityPpm = 0,
            ),
        )
        // Python/Web d31acc63. Contract 2.0 draws for the bill, then for the adjustment.
        val legacy = ScenarioOps.simulatePurchase(1_000L, start.plusDays(1), scenario.copy(contractVersion = "2.0"))
        assertEquals(965L, legacy.baseline.safeToSpendCents)
        assertEquals(-35L, legacy.withPurchase.safeToSpendCents)
        assertEquals(110_000L, legacy.withPurchase.probabilityNegativePpm)
        // Contract 3.0 keeps the $30 correction exact and draws only for the $55 bill.
        val comparison = ScenarioOps.simulatePurchase(1_000L, start.plusDays(1), scenario)
        assertEquals(1_005L, comparison.baseline.safeToSpendCents)
        assertEquals(5L, comparison.withPurchase.safeToSpendCents)
        assertEquals(50_000L, comparison.withPurchase.probabilityNegativePpm)
    }

    @Test
    fun debtMinimumKeepsTheLeapMonthAnchorAndCapsTheFinalPayment() {
        val debt = DebtEntity(
            id = 1,
            name = "Loan",
            balanceCents = 60_000L,
            aprBasisPoints = 1_200,
            minimumPaymentCents = 20_000L,
            dueDayOfMonth = 31,
        )
        val scenario = build(debts = listOf(debt), startDate = LocalDate.of(2028, 1, 31))
        assertEquals(
            listOf(
                LocalDate.of(2028, 1, 31) to -20_000L,
                LocalDate.of(2028, 2, 29) to -20_000L,
                LocalDate.of(2028, 3, 31) to -20_000L,
            ),
            ContractEngine.inWindowBaseEvents(scenario).map { it.date to it.amountCents },
        )

        val paidOff = build(debts = listOf(debt.copy(balanceCents = 21_000L, dueDayOfMonth = 1)))
        assertEquals(
            listOf(asOf to -20_000L, asOf.plusMonths(1) to -1_010L),
            ContractEngine.inWindowBaseEvents(paidOff).map { it.date to it.amountCents },
        )
    }

    @Test
    fun customBillsExpandIntoDatedEventsAndSuppressTheirOriginalSlot() {
        val custom = payment(5, frequency = "Custom", nextDate = "2026-01-01").copy(interval_days = 45)
        val skipped = BillOccurrenceEntity(
            id = 50,
            payment_id = custom.id,
            due_date = "2026-02-15",
            amount_cents = 10_000,
            is_paid = 1,
            original_due_date = "2026-02-15",
        )
        val events = ContractEngine.inWindowBaseEvents(
            build(payments = listOf(custom), occurrences = listOf(skipped), horizonDays = 100),
        ).filter { it.id?.startsWith("custom-payment-") == true }
        assertEquals(
            listOf(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-04-01")),
            events.map { it.date },
        )
    }

    @Test
    fun persistedOccurrenceOverrideReplacesTemplateAndReducesLinkedDebtCoverage() {
        val bill = payment(
            id = 7, amountCents = 5_000L, frequency = "Monthly", dayOfMonth = 15,
            nextDate = "2026-01-15",
        )
        val occurrence = BillOccurrenceEntity(
            id = 71, payment_id = bill.id, due_date = "2026-01-15", amount_cents = 2_000L,
            is_paid = 0, original_due_date = "2026-01-15", is_user_modified = 0,
        )
        val debt = DebtEntity(
            id = 18, name = "Loan", balanceCents = 100_000L, aprBasisPoints = 0,
            minimumPaymentCents = 3_000L, dueDayOfMonth = 15, linkedPaymentId = bill.id,
        )
        val events = ContractEngine.inWindowBaseEvents(
            build(
                payments = listOf(bill), debts = listOf(debt), occurrences = listOf(occurrence),
                startDate = asOf, horizonDays = 30,
            ),
        )
        assertEquals(
            listOf(LocalDate.of(2026, 1, 15) to -2_000L, LocalDate.of(2026, 1, 15) to -1_000L),
            events.map { it.date to it.amountCents }.sortedBy { it.second },
        )
    }

    @Test
    fun onlyAnExplicitActiveBillLinkReplacesTheEstimatedDebtSchedule() {
        val bill = payment(id = 7, amountCents = 30_000L, dayOfMonth = 10, nextDate = "2026-01-10")
        val debt = DebtEntity(
            id = 1,
            name = bill.name,
            balanceCents = 50_000L,
            aprBasisPoints = 0,
            minimumPaymentCents = bill.amount_cents,
            dueDayOfMonth = 10,
        )
        val linked = debt.copy(linkedPaymentId = bill.id)
        val unrelated = build(payments = listOf(bill), debts = listOf(debt), horizonDays = 30)
        val oneObligation = build(payments = listOf(bill), debts = listOf(linked), horizonDays = 30)
        val inactiveLink = build(
            payments = listOf(bill.copy(is_active = 0)),
            debts = listOf(linked, debt.copy(id = 2, isActive = false)),
            horizonDays = 30,
        )
        val separateEvents = ContractEngine.inWindowBaseEvents(unrelated)
        assertEquals(listOf(-30_000L, -30_000L), separateEvents.map { it.amountCents })
        assertEquals(listOf("payment-7", "debt-1-2026-01-10"), separateEvents.map { it.id })
        assertEquals(listOf(-30_000L), ContractEngine.inWindowBaseEvents(oneObligation).map { it.amountCents })
        assertEquals(listOf(-30_000L), ContractEngine.inWindowBaseEvents(inactiveLink).map { it.amountCents })
    }

    @Test
    fun aLinkedMonthlyBillOwnsThePeriodAndTheReserveIsNotCash() {
        val bill = payment(id = 250, amountCents = 30_000L, dayOfMonth = 15, nextDate = "2026-01-15")
        val debt = DebtEntity(
            id = 18,
            name = bill.name,
            balanceCents = 100_000L,
            aprBasisPoints = 0,
            minimumPaymentCents = 30_000L,
            dueDayOfMonth = 20,
            linkedPaymentId = bill.id,
        )
        val params = ContractSimulationParams(runs = 4, surpriseProbabilityPpm = 0, reserveCents = 10_000L)
        val purchase = TransactionEntity(
            id = 9, description = "Synthetic purchase", date = "2026-01-02",
            amount_cents = -4_000L, type = "expense", category = "Shopping",
        )
        val base = build(
            payments = listOf(bill), debts = listOf(debt), startingBalanceCents = 50_000L,
            horizonDays = 20, simulation = params,
        )
        assertEquals(
            listOf(LocalDate.parse("2026-01-15") to -30_000L),
            ContractEngine.inWindowBaseEvents(base).map { it.date to it.amountCents },
        )
        val baseline = ContractRunner.run(base)
        assertEquals(20_000L, baseline.forecast.minimumBalanceCents)
        assertEquals(20_000L, baseline.forecast.endingBalanceCents)
        assertEquals(10_000L, baseline.risk!!.safeToSpendCents)

        val withPurchase = build(
            payments = listOf(bill), debts = listOf(debt), startingBalanceCents = 50_000L,
            horizonDays = 20, simulation = params, transactions = listOf(purchase),
        )
        val updated = ContractRunner.run(withPurchase)
        assertEquals(16_000L, updated.forecast.endingBalanceCents)
        assertEquals(6_000L, updated.risk!!.safeToSpendCents)
    }

    @Test
    fun aPartialBillAndSameDayIncomeUseTheBillDateWithAnExclusiveBoundary() {
        val bill = payment(id = 7, amountCents = 20_000L, dayOfMonth = 15, nextDate = "2026-01-15")
        val debt = DebtEntity(
            id = 18, name = "Loan", balanceCents = 100_000L, aprBasisPoints = 0,
            minimumPaymentCents = 30_000L, dueDayOfMonth = 10, linkedPaymentId = bill.id,
        )
        val paycheck = income(amountCents = 10_000L, frequency = "One-time", nextDate = "2026-01-15")
        val beforeBill = build(payments = listOf(bill), debts = listOf(debt), horizonDays = 14)
        assertTrue(ContractEngine.inWindowBaseEvents(beforeBill).isEmpty())

        val scenario = build(
            payments = listOf(bill), debts = listOf(debt), incomes = listOf(paycheck),
            startingBalanceCents = 50_000L, horizonDays = 15,
        )
        val events = ContractEngine.inWindowBaseEvents(scenario)
        assertEquals(List(3) { LocalDate.parse("2026-01-15") }, events.map { it.date })
        assertEquals(10_000L, events.first().amountCents)
        assertEquals(setOf(-20_000L, -10_000L), events.drop(1).map { it.amountCents }.toSet())
        assertEquals(30_000L, ContractRunner.run(scenario).forecast.endingBalanceCents)
    }

    @Test
    fun aMovedLeapMonthBillCoversItsOriginalMonthButNotTheNextMonth() {
        val bill = payment(id = 9, amountCents = 30_000L, dayOfMonth = 31, nextDate = "2028-02-29")
        val debt = DebtEntity(
            id = 21, name = "Loan", balanceCents = 100_000L, aprBasisPoints = 0,
            minimumPaymentCents = 30_000L, dueDayOfMonth = 20, linkedPaymentId = bill.id,
        )
        val moved = BillOccurrenceEntity(
            id = 8, payment_id = bill.id, original_due_date = "2028-02-29",
            due_date = "2028-03-02", amount_cents = 30_000L, is_user_modified = 1,
        )
        val scenario = build(
            payments = listOf(bill), debts = listOf(debt), occurrences = listOf(moved),
            startDate = LocalDate.parse("2028-02-15"), horizonDays = 47,
        )
        assertEquals(
            listOf(LocalDate.parse("2028-03-02") to -30_000L, LocalDate.parse("2028-03-31") to -30_000L),
            ContractEngine.inWindowBaseEvents(scenario).map { it.date to it.amountCents },
        )
    }

    @Test
    fun anEarlierPaidOccurrenceAndAnEditedTemplateDoNotWithholdTheForecast() {
        val bill = payment(id = 7, amountCents = 30_000L, dayOfMonth = 25, nextDate = "2026-01-25")
        val debt = DebtEntity(
            id = 18, name = "Loan", balanceCents = 100_000L, aprBasisPoints = 0,
            minimumPaymentCents = 30_000L, dueDayOfMonth = 20, linkedPaymentId = bill.id,
        )
        val paid = BillOccurrenceEntity(
            id = 71, payment_id = bill.id, due_date = "2026-01-15", amount_cents = 30_000L, is_paid = 1,
            transaction_id = 1,
        )
        val scenario = build(
            payments = listOf(bill), debts = listOf(debt), occurrences = listOf(paid),
            startDate = LocalDate.parse("2026-01-20"), horizonDays = 10, startingBalanceCents = 50_000L,
        )
        assertEquals(
            listOf(LocalDate.parse("2026-01-25") to -30_000L),
            ContractEngine.inWindowBaseEvents(scenario).map { it.date to it.amountCents },
        )
    }

    @Test
    fun skippingLinkedBillLeavesDebtMinimumUnpaid() {
        val bill = payment(id = 7, amountCents = 30_000L, dayOfMonth = 28, nextDate = "2026-01-28")
        val debt = DebtEntity(
            id = 18, name = "Loan", balanceCents = 100_000L, aprBasisPoints = 0,
            minimumPaymentCents = 30_000L, dueDayOfMonth = 15, linkedPaymentId = bill.id,
        )
        val skipped = BillOccurrenceEntity(
            id = 71, payment_id = bill.id, due_date = "2026-01-28", amount_cents = 30_000L, is_paid = 1,
        )
        val scenario = build(
            payments = listOf(bill), debts = listOf(debt), occurrences = listOf(skipped),
            horizonDays = 31,
        )

        assertEquals(
            listOf(LocalDate.parse("2026-01-15") to -30_000L),
            ContractEngine.inWindowBaseEvents(scenario).map { it.date to it.amountCents },
        )
        val forecast = ContractRunner.run(scenario).forecast
        assertEquals(70_000L, forecast.minimumBalanceCents)
        assertEquals(70_000L, forecast.endingBalanceCents)
    }

    @Test
    fun unusableLinkedBillDoesNotEraseDebtMinimum() {
        val debt = DebtEntity(
            id = 1,
            name = "Card",
            balanceCents = 50_000L,
            aprBasisPoints = 0,
            minimumPaymentCents = 30_000L,
            dueDayOfMonth = 10,
            linkedPaymentId = 9,
        )
        val linkedBill = payment(
            id = 9,
            amountCents = 0L,
            frequency = "One-time",
            nextDate = "2026-01-10",
        ).copy(name = "Card")

        val scenario = build(payments = listOf(linkedBill), debts = listOf(debt), horizonDays = 30)

        assertEquals(listOf("debt-1-2026-01-10"), ContractEngine.inWindowBaseEvents(scenario).map { it.id })
        assertEquals(
            listOf(30_000L),
            ContractScenarioBridge.debtMinimumForecastEvents(
                ContractScenarioBridge.Inputs(
                    startingBalanceCents = 50_000L,
                    asOf = asOf,
                    incomes = emptyList(),
                    payments = listOf(linkedBill),
                    debts = listOf(debt),
                    horizonDays = 30,
                ),
            ).map { it.amount_cents },
        )
    }

    @Test
    fun oneTimeLinkedBillOnlyReplacesThatMonthsDebtMinimum() {
        val bill = payment(
            id = 12,
            amountCents = 30_000L,
            frequency = "One-time",
            nextDate = "2026-01-10",
        ).copy(name = "Loan")
        val debt = DebtEntity(
            id = 2,
            name = "Loan",
            balanceCents = 100_000L,
            aprBasisPoints = 0,
            minimumPaymentCents = 30_000L,
            dueDayOfMonth = 10,
            linkedPaymentId = bill.id,
        )

        val scenario = build(payments = listOf(bill), debts = listOf(debt), horizonDays = 90)

        assertEquals(
            listOf("payment-12", "debt-2-2026-02-10", "debt-2-2026-03-10"),
            ContractEngine.inWindowBaseEvents(scenario).map { it.id },
        )
    }

    @Test
    fun revolvingDebtUsesTheOpeningBalanceAndAnExclusiveEndDate() {
        val debt = DebtEntity(
            id = 1,
            name = "Card",
            balanceCents = 50_000L,
            aprBasisPoints = 1_200,
            minimumPaymentCents = 0,
            dueDayOfMonth = 10,
            kind = DebtKind.REVOLVING,
            minPaymentPercentBps = 400,
            minPaymentFloorCents = 1_500,
        )
        val scenario = build(debts = listOf(debt), horizonDays = 40)
        assertEquals(
            listOf(LocalDate.of(2026, 1, 10) to -2_000L),
            ContractEngine.inWindowBaseEvents(scenario).map { it.date to it.amountCents },
        )
    }

    @Test
    fun overdueDebtMinimumIsProjectedNowUnlessItsLinkedBillWasPaid() {
        val today = LocalDate.of(2026, 1, 20)
        val smallDebt = DebtEntity(
            id = 9,
            name = "Small Loan",
            balanceCents = 5_000L,
            aprBasisPoints = 0,
            minimumPaymentCents = 3_000L,
            dueDayOfMonth = 10,
        )
        val unlinkedOverdue = build(
            debts = listOf(smallDebt),
            horizonDays = 40,
            startDate = today,
        )
        assertEquals(
            listOf(
                today to -3_000L,
                LocalDate.of(2026, 2, 10) to -2_000L,
            ),
            ContractEngine.inWindowBaseEvents(unlinkedOverdue).map { it.date to it.amountCents },
        )

        val bill = payment(id = 7, amountCents = 30_000L, dayOfMonth = 10, nextDate = "2026-02-10")
        val debt = DebtEntity(
            id = 1,
            name = "Rent card",
            balanceCents = 50_000L,
            aprBasisPoints = 0,
            minimumPaymentCents = 30_000L,
            dueDayOfMonth = 10,
            linkedPaymentId = bill.id,
        )
        val overdue = build(
            payments = listOf(bill),
            debts = listOf(debt),
            horizonDays = 40,
            startDate = today,
        )

        assertEquals(
            listOf(today to -30_000L, LocalDate.of(2026, 2, 10) to -30_000L),
            ContractEngine.inWindowBaseEvents(overdue).map { it.date to it.amountCents },
        )

        val paidThisMonth = build(
            payments = listOf(bill),
            occurrences = listOf(
                BillOccurrenceEntity(
                    payment_id = bill.id,
                    due_date = "2026-01-10",
                    original_due_date = "2026-01-10",
                    amount_cents = bill.amount_cents,
                    is_paid = 1,
                    transaction_id = 1,
                ),
            ),
            debts = listOf(debt),
            horizonDays = 40,
            startDate = today,
        )
        assertEquals(
            listOf(LocalDate.of(2026, 2, 10) to -30_000L),
            ContractEngine.inWindowBaseEvents(paidThisMonth).map { it.date to it.amountCents },
        )
    }

    @Test
    fun movedLinkedBillFromEarlierThisMonthReplacesTheOverdueDebtMinimum() {
        val today = LocalDate.of(2026, 1, 20)
        val bill = payment(
            id = 7,
            amountCents = 30_000L,
            dayOfMonth = 10,
            nextDate = "2026-02-10",
        )
        val occurrence = BillOccurrenceEntity(
            payment_id = bill.id,
            due_date = "2026-01-25",
            original_due_date = "2026-01-10",
            amount_cents = bill.amount_cents,
            is_user_modified = 1,
        )
        val debt = DebtEntity(
            id = 1,
            name = "Rent card",
            balanceCents = 50_000L,
            aprBasisPoints = 0,
            minimumPaymentCents = 30_000L,
            dueDayOfMonth = 10,
            linkedPaymentId = bill.id,
        )
        val scenario = build(
            payments = listOf(bill),
            occurrences = listOf(occurrence),
            debts = listOf(debt),
            horizonDays = 40,
            startDate = today,
        )

        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 25) to -30_000L,
                LocalDate.of(2026, 2, 10) to -30_000L,
            ),
            ContractEngine.inWindowBaseEvents(scenario).map { it.date to it.amountCents },
        )
    }

    @Test
    fun linkedBillShortfallUsesOccurrenceAmountWithoutChargingPaidAmountAgain() {
        val bill = payment(
            id = 7,
            amountCents = 10_000L,
            dayOfMonth = 10,
            nextDate = "2026-02-10",
        )
        val debt = DebtEntity(
            id = 1,
            name = "Card",
            balanceCents = 100_000L,
            aprBasisPoints = 0,
            minimumPaymentCents = 30_000L,
            dueDayOfMonth = 15,
            linkedPaymentId = bill.id,
        )
        val inputs = ContractScenarioBridge.Inputs(
            startingBalanceCents = 100_000L,
            asOf = LocalDate.of(2026, 1, 20),
            incomes = emptyList(),
            payments = listOf(bill),
            billOccurrences = listOf(
                BillOccurrenceEntity(
                    payment_id = bill.id,
                    due_date = "2026-01-10",
                    original_due_date = "2026-01-10",
                    amount_cents = 10_000L,
                    is_paid = 1,
                    transaction_id = 1,
                ),
            ),
            debts = listOf(debt),
            horizonDays = 40,
        )

        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 20) to 20_000L,
                LocalDate.of(2026, 2, 10) to 20_000L,
            ),
            ContractScenarioBridge.debtMinimumForecastEvents(inputs).map { it.date to it.amount_cents },
        )
    }

    @Test
    fun revolvingMinimumsAccrueMonthlyInterestBeforeLaterDueDates() {
        val debt = DebtEntity(
            id = 1,
            name = "Card",
            balanceCents = 100_000L,
            aprBasisPoints = 12_000,
            minimumPaymentCents = 0L,
            dueDayOfMonth = 10,
            kind = DebtKind.REVOLVING,
            minPaymentPercentBps = 1_000,
        )

        val scenario = build(debts = listOf(debt), horizonDays = 90)

        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 10) to -10_000L,
                LocalDate.of(2026, 2, 10) to -9_900L,
                LocalDate.of(2026, 3, 10) to -9_801L,
            ),
            ContractEngine.inWindowBaseEvents(scenario).map { it.date to it.amountCents },
        )
    }

    /** MCD-0027: every product builder stamps the same (latest released) contract version. */
    @Test
    fun builtScenarioDeclaresTheLatestReleasedContractVersion() {
        val scenario = build(
            incomes = listOf(income()),
            payments = listOf(payment(1)),
        )
        assertEquals("3.0", scenario.contractVersion)
    }

    /** B-07 / MCD-0022: `anchor_day` is derived from the start day and preserved across clamping. */
    @Test
    fun monthlyPaymentWithNullDayOfMonthKeepsTheAnchorAcrossClampedMonths() {
        val scenario = build(payments = listOf(payment(id = 1, dayOfMonth = null, nextDate = "2026-01-31")))

        val dates = ContractEngine.inWindowBaseEvents(scenario).map { it.date }

        assertEquals(
            listOf(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 28), LocalDate.of(2026, 3, 31)),
            dates,
        )
        assertEquals(31, scenario.recurrences.single().anchorDay)
    }

    /** MCD-0014: overdue occurrences are not projected into the window. */
    @Test
    fun overdueRecurrenceOccurrencesAreNotProjected() {
        val scenario = build(
            payments = listOf(payment(id = 2, dayOfMonth = 15, nextDate = "2025-12-15")),
            horizonDays = 60,
        )

        val dates = ContractEngine.inWindowBaseEvents(scenario).map { it.date }

        assertEquals(listOf(LocalDate.of(2026, 1, 15), LocalDate.of(2026, 2, 15)), dates)
        assertFalse(dates.contains(LocalDate.of(2025, 12, 15)))
    }

    /** Paid template dates are suppressed with contract 1.1 `occurrence_exclusions` (MCD-0024). */
    @Test
    fun paidOccurrenceSuppressesTheMatchingTemplateDate() {
        val scenario = build(
            payments = listOf(payment(id = 3, dayOfMonth = 1, nextDate = "2026-01-01")),
            occurrences = listOf(
                BillOccurrenceEntity(
                    id = 10,
                    payment_id = 3,
                    due_date = "2026-01-01",
                    amount_cents = 10_000L,
                    is_paid = 1,
                )
            ),
        )

        val dates = ContractEngine.inWindowBaseEvents(scenario).map { it.date }

        assertEquals(listOf(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 3, 1)), dates)
    }

    /**
     * MC-07/C5 + MCD-0024: a paid occurrence in the MIDDLE of the window is suppressed.
     * The old prefix-only suppression (advancing the lower bound) could not express this.
     */
    @Test
    fun paidMiddleOccurrenceIsSuppressedNotOnlyAPrefix() {
        val scenario = build(
            payments = listOf(payment(id = 5, dayOfMonth = 1, nextDate = "2026-01-01")),
            occurrences = listOf(
                BillOccurrenceEntity(
                    id = 12,
                    payment_id = 5,
                    due_date = "2026-02-01",
                    amount_cents = 10_000L,
                    is_paid = 1,
                )
            ),
            horizonDays = 90,
        )

        val dates = ContractEngine.inWindowBaseEvents(scenario).map { it.date }

        assertEquals(
            listOf(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 1)),
            dates,
        )
        assertEquals(1, scenario.occurrenceExclusions.size)
    }

    /** User-moved unpaid occurrences become explicit events. */
    @Test
    fun userMovedOccurrenceBecomesAnExplicitEvent() {
        val scenario = build(
            payments = listOf(payment(id = 4, dayOfMonth = 1, nextDate = "2026-01-01")),
            occurrences = listOf(
                BillOccurrenceEntity(
                    id = 11,
                    payment_id = 4,
                    due_date = "2026-01-20",
                    original_due_date = "2026-01-01",
                    amount_cents = 12_000L,
                    is_paid = 0,
                    is_user_modified = 1,
                )
            ),
            horizonDays = 40,
        )

        val events = ContractEngine.inWindowBaseEvents(scenario).map { it.date.toString() to it.amountCents }

        assertTrue(events.contains("2026-01-20" to -12_000L))
        assertFalse(events.any { it.first == "2026-01-01" })
    }

    @Test
    fun moveOntoTheNextRegularDateKeepsThatPeriodsOwnBillAndDebtCoverage() {
        val bill = payment(id = 4, amountCents = 30_000L, dayOfMonth = 15, nextDate = "2026-01-15")
        val debt = DebtEntity(
            id = 2,
            name = "Loan",
            balanceCents = 60_000L,
            aprBasisPoints = 0,
            minimumPaymentCents = 30_000L,
            dueDayOfMonth = 20,
            linkedPaymentId = bill.id,
        )
        val moved = BillOccurrenceEntity(
            id = 11,
            payment_id = bill.id,
            due_date = "2026-02-15",
            original_due_date = "2026-01-15",
            amount_cents = 30_000L,
            is_user_modified = 1,
        )
        val scenario = build(
            payments = listOf(bill),
            occurrences = listOf(moved),
            debts = listOf(debt),
            startingBalanceCents = 50_000L,
            horizonDays = 59,
        )

        val events = ContractEngine.inWindowBaseEvents(scenario)
        assertEquals(setOf("occurrence-11", "payment-4"), events.map { it.id }.toSet())
        assertEquals(List(2) { LocalDate.of(2026, 2, 15) to -30_000L }, events.map { it.date to it.amountCents })
    }

    /** The first in-window income occurrence uses `expected_amount_cents`, later ones do not. */
    @Test
    fun expectedIncomeAmountAppliesToFirstInWindowOccurrenceOnly() {
        val scenario = build(
            incomes = listOf(income(id = 1, expected = 80_000L, nextDate = "2026-01-05")),
            horizonDays = 45,
        )

        val incomes = ContractEngine.inWindowBaseEvents(scenario)
            .filter { it.type == "income" }
            .map { it.date to it.amountCents }

        assertEquals(
            listOf(LocalDate.of(2026, 1, 5) to 80_000L, LocalDate.of(2026, 2, 5) to 100_000L),
            incomes,
        )
    }

    /** B-05 / MCD-0010: an already-negative opening balance is negative from `as_of`. */
    @Test
    fun negativeOpeningBalanceIsFirstNegativeAtAsOf() {
        val scenario = build(
            incomes = listOf(income(nextDate = "2026-01-10")),
            startingBalanceCents = -5_000L,
        )

        val result = ContractRunner.run(scenario)

        assertEquals(asOf, result.forecast.firstNegativeDate)
    }

    /** B-05: opening-negative counts toward the negative-balance probability. */
    @Test
    fun negativeOpeningBalanceCountsTowardNegativeProbability() {
        val simulation = ContractSimulationParams(
            runs = 50,
            seed = 1,
            incomeVariationMin = 0,
            incomeVariationMax = 0,
            surpriseProbabilityPpm = 0,
        )
        val scenario = build(
            incomes = listOf(income(nextDate = "2026-01-10")),
            startingBalanceCents = -5_000L,
            simulation = simulation,
        )

        val risk = ContractRunner.run(scenario).risk!!

        assertEquals(1_000_000L, risk.negativeBalanceProbabilityPpm)
        assertTrue(risk.safeToSpendCents < 0L)
    }

    /** MCD-0025: resolved bill categories reach the recurrence and calibrator ranges reach params. */
    @Test
    fun billCategoriesAndCalibrationRangesReachTheContract() {
        val scenario = build(
            payments = listOf(payment(id = 7, dayOfMonth = 10, nextDate = "2026-01-10")),
            paymentCategories = mapOf(7 to "housing"),
        )
        assertEquals("housing", scenario.recurrences.single().category)

        val params = ContractScenarioBridge.simulationParams(
            MonteCarloCalibration.defaults().copy(expenseCategoryVariation = mapOf("food" to 10..20))
        )
        assertEquals(10..20, params.expenseCategoryVariation["food"])
    }

    /** Calibration defaults map onto the contract simulation block (ppm scaling). */
    @Test
    fun calibrationMapsOntoContractSimulation() {
        val params = ContractScenarioBridge.simulationParams(MonteCarloCalibration.defaults())

        assertEquals(500, params.runs)
        assertEquals(42L, params.seed)
        assertEquals(-8, params.incomeVariationMin)
        assertEquals(8, params.incomeVariationMax)
        assertEquals(150_000, params.surpriseProbabilityPpm)
        assertEquals(2_000, params.surpriseAmountMin)
        assertEquals(15_000, params.surpriseAmountMax)
    }
}
