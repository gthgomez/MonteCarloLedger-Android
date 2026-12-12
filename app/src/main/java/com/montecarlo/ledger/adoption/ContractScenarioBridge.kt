package com.montecarlo.ledger.adoption

import com.montecarlo.ledger.contract.ContractDebt
import com.montecarlo.ledger.contract.ContractEngine
import com.montecarlo.ledger.contract.ContractEvent
import com.montecarlo.ledger.contract.ContractMoney
import com.montecarlo.ledger.contract.ContractRecurrence
import com.montecarlo.ledger.contract.ContractRecurrenceExclusion
import com.montecarlo.ledger.contract.ContractScenario
import com.montecarlo.ledger.contract.ContractSimulationParams
import com.montecarlo.ledger.data.BillOccurrenceEntity
import com.montecarlo.ledger.data.DebtEntity
import com.montecarlo.ledger.data.IncomeEntity
import com.montecarlo.ledger.data.PaymentEntity
import com.montecarlo.ledger.data.TransactionEntity
import com.montecarlo.ledger.processing.MonteCarloCalibration
import com.montecarlo.ledger.processing.RecurrenceMath
import com.montecarlo.ledger.processing.PaymentSchedule
import com.montecarlo.ledger.processing.ForecastEvent
import com.montecarlo.ledger.sync.CanonicalVaultMapper
import com.montecarlo.ledger.util.LedgerDate
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Bridges repository/DB state into a canonical [ContractScenario] for the Kotlin contract
 * engine (MC-06b, AD-1). This is the only place product rows are translated into contract
 * primitives, so the contract engine itself stays a pure, clock-free library.
 *
 * Semantics adopted from MonteCarlo Contract 1.0:
 *  - `as_of` is supplied explicitly by the caller; this bridge never reads a clock (MCD-0001).
 *  - `starting_balance_cents` is the resolved seed balance; posted transactions are already
 *    folded into it and are not replayed as events (MCD-0013).
 *  - Recurrence `start_date` is a lower bound and `anchor_day` sets the day of month; the
 *    contract engine projects from the original start, so a clamped month cannot move the
 *    anchor (MCD-0022 / bug B-07).
 *  - Occurrences dated before `as_of` are **not** projected (MCD-0014 / bug D-14). Paid or
 *    user-moved template dates are suppressed by contract 1.1 `occurrence_exclusions` (MCD-0024);
 *    user-moved unpaid occurrences become explicit events.
 *
 * Suppression (paid / user-moved occurrences) is expressed with contract 1.1
 * `occurrence_exclusions` (MCD-0024), so an occurrence anywhere in the window — not only a prefix —
 * can be removed. The recurrence keeps its original `start_date` so the month anchor stays exact;
 * individual suppressed occurrences are excluded by `(recurrence_id, date)`.
 */
object ContractScenarioBridge {

    /**
     * Contract revision these scenarios declare.
     *
     * MCD-0027: product-built scenarios stamp the latest released version, exactly like the Python
     * and TypeScript builders. Declaring 1.2 here made an Android scenario carry different version
     * metadata from the identical scenario built elsewhere.
     */
    private const val CONTRACT_VERSION = "2.0"

    // Python and Web compare Unicode code points, not UTF-16 code units or localized names.
    private val codePointOrder = Comparator<String> { left, right ->
        var index = 0
        while (index < left.length && index < right.length) {
            val a = left.codePointAt(index)
            val b = right.codePointAt(index)
            if (a != b) return@Comparator a.compareTo(b)
            index += Character.charCount(a)
        }
        left.length.compareTo(right.length)
    }

    // Debt minimums are ordinary expenses. Rank adjustments last among planned events,
    // keeping the default sequence so simulated surprises still come after all planned events.
    private val productEventOrder = compareBy<ContractEvent> { it.type == "adjustment" }
        .thenBy(codePointOrder) { it.name.orEmpty() }
        .thenBy { it.amountCents }
        .thenBy(codePointOrder) { it.category.orEmpty() }

    data class Inputs(
        val startingBalanceCents: Long,
        val asOf: LocalDate,
        val incomes: List<IncomeEntity>,
        val payments: List<PaymentEntity>,
        val billOccurrences: List<BillOccurrenceEntity> = emptyList(),
        val simulation: ContractSimulationParams? = null,
        val horizonDays: Int = 90,
        val scenarioId: String = "dashboard",
        /** Resolved bill categories (contract 1.2): payment id -> category. */
        val paymentCategories: Map<Int, String> = emptyMap(),
        val debts: List<DebtEntity> = emptyList(),
        val transactions: List<TransactionEntity> = emptyList(),
    )

    /** Builds the canonical scenario. Callers pass `asOf` from the UI/ViewModel clock boundary. */
    fun build(inputs: Inputs): ContractScenario {
        val endExclusive = inputs.asOf.plusDays(inputs.horizonDays.toLong())
        val activePayments = inputs.payments.filter { it.is_active != 0 }
        val paymentById = activePayments.associateBy { it.id }
        val suppressed = suppressedDates(inputs.billOccurrences)
        val representedPayments = representedPaymentSlots(inputs, activePayments, endExclusive, suppressed)

        val explicit = ArrayList<ContractEvent>()
        var inputIndex = 0

        // Persisted unpaid occurrences are authoritative. Past-due ones affect cash today.
        for (occurrence in inputs.billOccurrences) {
            if (occurrence.is_paid != 0) continue
            val payment = paymentById[occurrence.payment_id] ?: continue
            val due = LedgerDate.parseIsoOrNull(occurrence.due_date) ?: continue
            if (!due.isBefore(endExclusive)) continue
            val amount = -abs(occurrence.amount_cents)
            if (amount == 0L) continue
            explicit.add(
                ContractEvent(
                    id = "occurrence-${occurrence.id}",
                    name = payment.name,
                    date = maxOf(due, inputs.asOf),
                    amountCents = amount,
                    type = "expense",
                    sequence = null,
                    inputIndex = inputIndex++,
                    category = inputs.paymentCategories[payment.id],
                )
            )
        }
        // Posted transactions after `asOf` are future cash events, not opening balance. The
        // caller resolves the opening seed from the full ledger, so future rows are reintroduced
        // here on their actual dates to keep receipt/expense timing visible.
        inputs.transactions
            .filter { it.date > inputs.asOf.toString() && it.date < endExclusive.toString() }
            .forEach { transaction ->
                val date = LedgerDate.parseIsoOrNull(transaction.date) ?: return@forEach
                val eventType = transaction.type.lowercase()
                explicit.add(
                    ContractEvent(
                        id = "transaction-${transaction.id}",
                        name = transaction.description.ifBlank { transaction.category },
                        date = date,
                        amountCents = transaction.amount_cents,
                        type = eventType,
                        sequence = null,
                        inputIndex = inputIndex++,
                    )
                )
            }
        debtMinimumEvents(inputs, paymentById, representedPayments, endExclusive)
            .mapTo(explicit) { it.copy(inputIndex = inputIndex++) }

        val recurrences = ArrayList<ContractRecurrence>()
        val exclusions = ArrayList<ContractRecurrenceExclusion>()
        inputs.incomes.forEach { income ->
            recurrenceForIncome(income, inputs.asOf, endExclusive)?.let(recurrences::add)
        }
        activePayments.forEach { payment ->
            val category = inputs.paymentCategories[payment.id]
            if (payment.frequency == "Custom") {
                val intervalDays = payment.interval_days
                    ?: throw IllegalArgumentException("Custom bill ${payment.id} is missing interval_days.")
                require(intervalDays in 1..730) { "Custom bill intervals must be 1..730 days." }
                var due = LedgerDate.parseIsoOrNull(payment.next_date)
                    ?: throw IllegalArgumentException("Custom bill ${payment.id} needs a valid due date.")
                due = PaymentSchedule.customDueOnOrAfter(due, inputs.asOf, intervalDays)
                    ?: throw IllegalArgumentException("Custom bill ${payment.id} has an invalid interval.")
                while (due < endExclusive) {
                    val slot = payment.id to due.toString()
                    if (!due.isBefore(inputs.asOf) && slot !in suppressed) {
                        explicit.add(
                            ContractEvent(
                                id = "custom-payment-${payment.id}-$due",
                                name = payment.name,
                                date = due,
                                amountCents = -abs(payment.amount_cents),
                                type = "expense",
                                sequence = null,
                                inputIndex = inputIndex++,
                                category = category,
                            ),
                        )
                    }
                    due = RecurrenceMath.nextDate(due, payment.frequency, payment.day_of_month, intervalDays)
                        ?: break
                }
                return@forEach
            }
            buildPaymentRecurrence(payment, inputs.asOf, endExclusive, suppressed, category)?.let {
                recurrences.add(it.recurrence)
                exclusions.addAll(it.exclusions)
            }
        }

        return ContractScenario(
            scenarioId = inputs.scenarioId,
            asOf = inputs.asOf,
            startingBalanceCents = inputs.startingBalanceCents,
            horizonDays = inputs.horizonDays,
            events = explicit,
            recurrences = recurrences,
            simulation = inputs.simulation,
            contractVersion = CONTRACT_VERSION,
            occurrenceExclusions = exclusions,
            productEventOrder = productEventOrder,
        )
    }

    /**
     * Debt cash events in the same form used by the contract scenario, for native dashboard
     * summaries and widgets. This keeps the no-contract path from silently dropping obligations.
     */
    fun debtMinimumForecastEvents(inputs: Inputs): List<ForecastEvent> {
        val endExclusive = inputs.asOf.plusDays(inputs.horizonDays.toLong())
        val activePayments = inputs.payments.filter { it.is_active != 0 }
        val representedPayments = representedPaymentSlots(
            inputs,
            activePayments,
            endExclusive,
            suppressedDates(inputs.billOccurrences),
        )
        return debtMinimumEvents(
            inputs, activePayments.associateBy { it.id }, representedPayments, endExclusive,
        ).map { event ->
            ForecastEvent(
                date = event.date,
                description = "Debt payment: ${event.name}",
                amount_cents = -event.amountCents,
                type = "bill",
                recurrenceLabel = "Debt minimum",
            )
        }
    }

    private data class PaymentCoverage(val cents: Long, val paid: Boolean)

    /** Amounts represented by each linked payment's original scheduled slot. */
    private fun representedPaymentSlots(
        inputs: Inputs,
        activePayments: List<PaymentEntity>,
        endExclusive: LocalDate,
        suppressed: Set<Pair<Int, String>>,
    ): Map<Int, Map<LocalDate, PaymentCoverage>> {
        if (endExclusive <= inputs.asOf) return emptyMap()
        // Locate the bill's slot even when the last month is only partly visible.
        // A bill due after the window must not pull its linked minimum into it.
        val periodEnd = YearMonth.from(endExclusive.minusDays(1)).plusMonths(1).atDay(1)
        val slotsByPayment = mutableMapOf<Int, MutableMap<LocalDate, PaymentCoverage>>()
        activePayments.forEach { payment ->
            val recurrence = buildPaymentRecurrence(
                payment = payment,
                asOf = inputs.asOf,
                endExclusive = periodEnd,
                suppressed = suppressed,
                category = inputs.paymentCategories[payment.id],
            )
            if (recurrence != null) {
                ContractEngine.generateOccurrences(recurrence.recurrence, periodEnd)
                    .filter { !it.isBefore(inputs.asOf) && Pair(payment.id, it.toString()) !in suppressed }
                    .forEach { date ->
                        slotsByPayment.getOrPut(payment.id) { mutableMapOf() }[date] =
                            PaymentCoverage(payment.amount_cents, paid = false)
                    }
            }
        }
        inputs.billOccurrences.forEach { occurrence ->
            // Skip suppresses the scheduled bill without posting a debt payment.
            if (occurrence.is_paid != 0 && occurrence.transaction_id == null) return@forEach
            val payment = activePayments.firstOrNull { it.id == occurrence.payment_id }
                ?.takeIf { it.amount_cents > 0L } ?: return@forEach
            val original = LedgerDate.parseIsoOrNull(occurrence.original_due_date ?: occurrence.due_date)
                ?: return@forEach
            // Keep the original obligation period even when cash moves to another month.
            if (occurrence.amount_cents > 0L) {
                val prior = slotsByPayment.getOrPut(payment.id) { mutableMapOf() }.put(
                    original,
                    PaymentCoverage(occurrence.amount_cents, paid = occurrence.is_paid != 0),
                )
                require(prior == null) { "Payment ${payment.id} has duplicate occurrences for $original" }
            }
        }
        return slotsByPayment.mapValues { (_, slots) -> slots.toMap() }
    }

    /**
     * Turns debt minimums not already represented by a linked bill in that month into cash events.
     * The opening debt balance estimates the first minimum.
     * Later months accrue interest on the remaining balance before computing their minimum.
     */
    private fun debtMinimumEvents(
        inputs: Inputs,
        activePayments: Map<Int, PaymentEntity>,
        representedPaymentSlots: Map<Int, Map<LocalDate, PaymentCoverage>>,
        endExclusive: LocalDate,
    ): List<ContractEvent> {
        if (endExclusive <= inputs.asOf) return emptyList()
        val debts = inputs.debts
        val liabilities = CanonicalVaultMapper.liabilitiesFromDebts(debts).sortedBy { it.id }
        val activeDebts = debts.filter { it.isActive }
        // A dangling/inactive link is unusable and therefore cannot suppress the debt minimum;
        // this keeps malformed local rows fail-safe without erasing the obligation.
        val linkedIds = activeDebts.mapNotNull { it.linkedPaymentId?.takeIf { id -> id in activePayments } }
        require(linkedIds.size == linkedIds.toSet().size) {
            "Each payment may be linked to at most one active debt"
        }
        val linkedPaymentByDebtId = activeDebts.associate { it.id.toString() to it.linkedPaymentId }
        ContractDebt.validateLiabilities(liabilities)
        val events = ArrayList<ContractEvent>()
        for (liability in liabilities) {
            val paymentId = linkedPaymentByDebtId[liability.id]
            val payment = activePayments[paymentId]
            val slots = representedPaymentSlots[paymentId].orEmpty()
            val frequency = payment?.let { contractFrequency(it.frequency) }
            val firstBillDate = payment?.let { LedgerDate.parseIsoOrNull(it.next_date) }
            val anchor = payment?.day_of_month ?: firstBillDate?.dayOfMonth
            var month = YearMonth.from(inputs.asOf)
            var first = true
            var balance = liability.balanceCents
            while (balance > 0L && month.atDay(1).isBefore(endExclusive)) {
                val storedDue = month.atDay(minOf(liability.dueDayOfMonth, month.lengthOfMonth()))
                val slot = if (frequency == "monthly" || frequency == "onetime") {
                    val scheduled = if (frequency == "monthly") {
                        anchor?.let { month.atDay(minOf(it, month.lengthOfMonth())) }
                    } else {
                        firstBillDate
                    }
                    // A template edit can leave a historical occurrence at another date in
                    // the same month. Prefer the current slot; otherwise use the stored slot.
                    slots.keys.asSequence().filter { YearMonth.from(it) == month }.minWithOrNull(
                        compareBy<LocalDate> { it != scheduled }
                            .thenBy { slots[it]?.paid == true }
                            .thenBy { it },
                    )
                } else {
                    // Other recurring frequencies have no portable month-level link semantics.
                    storedDue.takeIf { it in slots }
                }
                val due = slot ?: storedDue
                if (!due.isBefore(endExclusive)) break
                month = month.plusMonths(1)
                // A current-month minimum whose due day has passed is still an outstanding
                // obligation unless a linked bill covers it in this period.
                // Project it at the as-of date so it reduces available cash immediately.
                val eventDate = maxOf(due, inputs.asOf)

                if (!first) {
                    val interest = ContractMoney.toLong(
                        ContractDebt.monthlyInterest(balance, liability.aprBasisPoints),
                    )
                    balance = ContractMoney.checkedAdd(balance, interest)
                }
                first = false
                val minimum = ContractDebt.minimumPaymentCents(liability, balance)
                val coverage = slots[slot]
                val shortfall = (minimum - (coverage?.cents ?: 0L)).coerceAtLeast(0L)
                // Starting debt is the amount still owed. Only future payments reduce it.
                balance -= if (coverage?.paid == true) shortfall else minimum
                if (shortfall > 0L) {
                    events.add(
                        ContractEvent(
                            id = "debt-${liability.id}-$due",
                            name = liability.name,
                            date = eventDate,
                            amountCents = -shortfall,
                            type = "expense",
                            sequence = null,
                            inputIndex = events.size,
                        ),
                    )
                }
            }
        }
        return events
    }

    /**
     * Maps a [MonteCarloCalibration] onto the contract's simulation block.
     *
     * Contract 1.2 (MCD-0025) represents per-category expense variation; the calibrator's ranges
     * are carried through, with the scalar range as the fallback for uncategorized bills.
     */
    fun simulationParams(
        calibration: MonteCarloCalibration,
        runs: Int = CanonicalSimulationConfig.RUNS,
        seed: Long = CanonicalSimulationConfig.SEED,
        reserveCents: Long = 0,
    ): ContractSimulationParams = ContractSimulationParams(
        runs = runs,
        seed = seed,
        incomeVariationMin = calibration.incomeVariationMin,
        incomeVariationMax = calibration.incomeVariationMax,
        expenseVariationMin = calibration.expenseVariationMin,
        expenseVariationMax = calibration.expenseVariationMax,
        expenseCategoryVariation = calibration.expenseCategoryVariation,
        surpriseProbabilityPpm = (calibration.surpriseProbability * 1_000_000.0).roundToInt().coerceIn(0, 1_000_000),
        surpriseAmountMin = calibration.surpriseAmountMin,
        surpriseAmountMax = calibration.surpriseAmountMax,
        quantileNum = 1,
        quantileDen = 10,
        reserveCents = reserveCents,
    )

    private fun recurrenceForIncome(
        income: IncomeEntity,
        asOf: LocalDate,
        endExclusive: LocalDate,
    ): ContractRecurrence? {
        val start = LedgerDate.parseIsoOrNull(income.next_date) ?: return null
        if (income.amount_cents <= 0L) return null
        val frequency = contractFrequency(income.frequency) ?: return null
        val recurrence = ContractRecurrence(
            id = "income-${income.id}",
            name = income.name,
            type = "income",
            amountCents = income.amount_cents,
            frequency = frequency,
            startDate = start,
            anchorDay = income.day_of_month ?: start.dayOfMonth,
            endDate = null,
            expectedAmountCents = income.expectedAmountCents,
        )
        // Drop recurrences that never land inside the half-open window. Overdue occurrences
        // are intentionally excluded rather than hoisted to `as_of` (MCD-0014).
        val dates = ContractEngine.generateOccurrences(recurrence, endExclusive)
        return recurrence.takeIf { dates.any { !it.isBefore(asOf) } }
    }

    private data class PaymentRecurrence(
        val recurrence: ContractRecurrence,
        val exclusions: List<ContractRecurrenceExclusion>,
    )

    private fun buildPaymentRecurrence(
        payment: PaymentEntity,
        asOf: LocalDate,
        endExclusive: LocalDate,
        suppressed: Set<Pair<Int, String>>,
        category: String?,
    ): PaymentRecurrence? {
        val start = com.montecarlo.ledger.processing.PaymentSchedule.firstDueInOrBeforeWindow(
            payment.frequency, payment.day_of_month, payment.next_date, asOf,
        ) ?: return null
        val amount = -abs(payment.amount_cents)
        if (amount >= 0L) return null
        val frequency = contractFrequency(payment.frequency) ?: return null
        val recurrence = ContractRecurrence(
            id = "payment-${payment.id}",
            name = payment.name,
            type = "expense",
            amountCents = amount,
            frequency = frequency,
            startDate = start,
            anchorDay = payment.day_of_month
                ?: LedgerDate.parseIsoOrNull(payment.next_date)?.dayOfMonth
                ?: start.dayOfMonth,
            endDate = null,
            expectedAmountCents = null,
            category = category,
        )
        val inWindow = ContractEngine.generateOccurrences(recurrence, endExclusive)
            .filter { !it.isBefore(asOf) }
        // Keep the original start date (so `anchor_day` stays exact) and suppress individual
        // occurrences with exclusions rather than advancing the lower bound, so a suppression in
        // the MIDDLE of the window is representable (contract 1.1, MCD-0024 / MC-07 C5).
        val exclusions = inWindow
            .filter { date -> Pair(payment.id, date.toString()) in suppressed }
            .map { date -> ContractRecurrenceExclusion(recurrenceId = recurrence.id, date = date) }
        if (exclusions.size >= inWindow.size) return null
        return PaymentRecurrence(recurrence = recurrence, exclusions = exclusions)
    }

    /** Mirrors [com.montecarlo.ledger.processing.TimelineService] paid/skipped/moved suppression. */
    private fun suppressedDates(occurrences: List<BillOccurrenceEntity>): Set<Pair<Int, String>> =
        occurrences.mapTo(HashSet()) {
            it.payment_id to (it.original_due_date ?: it.due_date)
        }

    /** Product spellings -> contract frequency names. Unknown/unsupported values are dropped. */
    private fun contractFrequency(raw: String): String? = when (RecurrenceMath.normalizeFrequency(raw)) {
        "weekly" -> "weekly"
        "biweekly" -> "biweekly"
        "semimonthly" -> "semimonthly"
        "monthly" -> "monthly"
        "bimonthly" -> "bimonthly"
        "quarterly" -> "quarterly"
        "semiannual", "semiannually" -> "semiannually"
        "annual", "annually", "yearly" -> "annually"
        "onetime" -> "onetime"
        else -> null
    }
}
