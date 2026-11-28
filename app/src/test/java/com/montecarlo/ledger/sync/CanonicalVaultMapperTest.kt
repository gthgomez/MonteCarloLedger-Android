package com.montecarlo.ledger.sync

import com.montecarlo.ledger.data.DebtEntity
import com.montecarlo.ledger.data.BillOccurrenceEntity
import com.montecarlo.ledger.data.PaymentEntity
import com.montecarlo.ledger.data.TransactionEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalVaultMapperTest {
    private val bill = PaymentEntity(
        id = 7,
        name = "Card payment",
        amount_cents = 2_500L,
        frequency = "Monthly",
        day_of_month = 10,
        next_date = "2026-12-10",
    )

    private fun debt(
        id: Long,
        active: Boolean = true,
        linkedPaymentId: Int? = null,
    ) = DebtEntity(
        id = id,
        name = "Card $id",
        balanceCents = 50_000L,
        aprBasisPoints = 1_900,
        minimumPaymentCents = 2_500L,
        dueDayOfMonth = 10,
        linkedPaymentId = linkedPaymentId,
        isActive = active,
    )

    private fun snapshot(debts: List<DebtEntity>, payments: List<PaymentEntity> = emptyList()) =
        Json.parseToJsonElement(
            CanonicalVaultMapper.buildSnapshot(
                ledgerBalanceCents = 0L,
                incomes = emptyList(),
                payments = payments,
                transactions = emptyList(),
                occurrences = emptyList(),
                debts = debts,
                updatedAtIso = "2026-11-21T00:00:00Z",
            ).toString(),
        ).jsonObject

    @Test
    fun simpleActiveDebtsRemainV21AndOmitV22Fields() {
        val liability = snapshot(listOf(debt(1))).getValue("liabilities").jsonArray.single().jsonObject
        assertEquals("2.1", snapshot(listOf(debt(1))).getValue("version").toString().trim('"'))
        assertFalse("is_active" in liability)
        assertFalse("linked_payment_id" in liability)
    }

    @Test
    fun linkedAndInactiveDebtsUseV22AndPreserveFields() {
        val root = snapshot(listOf(debt(1, linkedPaymentId = 7), debt(2, active = false)), listOf(bill))
        assertEquals("2.2", root.getValue("version").toString().trim('"'))
        val rows = root.getValue("liabilities").jsonArray.map { it.jsonObject }
        assertEquals(2, rows.size)
        assertEquals(7, rows[0].getValue("linked_payment_id").toString().toInt())
        assertTrue(rows[0].getValue("is_active").toString().toBoolean())
        assertFalse(rows[1].getValue("is_active").toString().toBoolean())
        assertNull(rows[1]["linked_payment_id"])
    }

    @Test
    fun accountLinkedDebtStillFailsClosed() {
        val failure = runCatching {
            snapshot(listOf(debt(1).copy(linkedAccountId = 9L)))
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
    }

    @Test
    fun duplicateOrInactiveLinkedPaymentsFailClosed() {
        val duplicate = runCatching {
            snapshot(listOf(debt(1, linkedPaymentId = 7), debt(2, linkedPaymentId = 7)), listOf(bill))
        }.exceptionOrNull()
        assertTrue(duplicate is IllegalArgumentException)

        val inactive = runCatching {
            snapshot(listOf(debt(1, linkedPaymentId = 7)), listOf(bill.copy(is_active = 0)))
        }.exceptionOrNull()
        assertTrue(inactive is IllegalArgumentException)
    }

    @Test
    fun newSchedulesAndNativeOccurrenceAmountsEmitV23WithoutLosingIds() {
        val custom = bill.copy(frequency = "Custom", interval_days = 45, next_date = "2027-01-24")
        val occurrence = BillOccurrenceEntity(
            id = 99, payment_id = custom.id, due_date = "2026-12-10", amount_cents = 1_700,
            is_paid = 1, transaction_id = 30, original_due_date = "2026-12-10",
        )
        val transaction = TransactionEntity(
            id = 30, description = "Adjusted bill", amount_cents = -1_700, date = "2026-12-10",
            type = "expense", category = "bills",
        )
        val root = Json.parseToJsonElement(
            CanonicalVaultMapper.buildSnapshot(
                ledgerBalanceCents = -1_700, incomes = emptyList(), payments = listOf(custom),
                transactions = listOf(transaction), occurrences = listOf(occurrence), debts = emptyList(),
                updatedAtIso = "2026-11-28T00:00:00Z",
            ).toString(),
        ).jsonObject
        assertEquals("2.3", root.getValue("version").toString().trim('"'))
        val payment = root.getValue("payments").jsonArray.single().jsonObject
        assertEquals("Custom", payment.getValue("recurrence").toString().trim('"'))
        assertEquals("45", payment.getValue("interval_days").toString())
        val row = root.getValue("bill_occurrences").jsonArray.single().jsonObject
        assertEquals("99", row.getValue("id").toString().trim('"'))
        assertEquals("1700", row.getValue("amount_cents").toString())
        assertEquals("30", row.getValue("transaction_id").toString().trim('"'))
    }

    @Test
    fun explicitEqualAmountOverrideRetainsV23Intent() {
        val row = BillOccurrenceEntity(
            id = 51, payment_id = bill.id, due_date = bill.next_date, amount_cents = bill.amount_cents,
            has_amount_override = 1,
        )
        val root = Json.parseToJsonElement(
            CanonicalVaultMapper.buildSnapshot(
                ledgerBalanceCents = 0L, incomes = emptyList(), payments = listOf(bill),
                transactions = emptyList(), occurrences = listOf(row), debts = emptyList(), updatedAtIso = "stamp",
            ).toString(),
        ).jsonObject
        assertEquals("2.3", root.getValue("version").toString().trim('"'))
        assertEquals(
            bill.amount_cents.toString(),
            root.getValue("bill_occurrences").jsonArray.single().jsonObject.getValue("amount_cents").toString(),
        )
    }

    @Test
    fun v23RetainsV22DebtLinkAndInactiveLiabilityFields() {
        val custom = bill.copy(id = 8, frequency = "Custom", interval_days = 45, next_date = "2027-01-24")
        val root = snapshot(
            listOf(debt(1, linkedPaymentId = 7), debt(2, active = false)),
            listOf(bill, custom),
        )
        assertEquals("2.3", root.getValue("version").toString().trim('"'))
        val liabilities = root.getValue("liabilities").jsonArray.map { it.jsonObject }
        assertEquals("7", liabilities[0].getValue("linked_payment_id").toString().trim('"'))
        assertTrue(liabilities[0].getValue("is_active").toString().toBoolean())
        assertFalse(liabilities[1].getValue("is_active").toString().toBoolean())
    }

    @Test
    fun v23ScheduleAmountsAndCustomIntervalFailClosedWhenInvalid() {
        val noInterval = runCatching {
            CanonicalVaultMapper.buildSnapshot(
                ledgerBalanceCents = 0L, incomes = emptyList(), payments = listOf(bill.copy(frequency = "Custom")),
                transactions = emptyList(), occurrences = emptyList(), debts = emptyList(), updatedAtIso = "stamp",
            )
        }.exceptionOrNull()
        assertTrue(noInterval is IllegalArgumentException)

        val badOverride = runCatching {
            CanonicalVaultMapper.buildSnapshot(
                ledgerBalanceCents = 0L, incomes = emptyList(), payments = listOf(bill),
                transactions = emptyList(),
                occurrences = listOf(BillOccurrenceEntity(1, bill.id, "2026-12-10", 0L)),
                debts = emptyList(), updatedAtIso = "stamp",
            )
        }.exceptionOrNull()
        assertTrue(badOverride is IllegalArgumentException)
    }

    @Test
    fun duplicateCurrentDueDatesFailBeforePortableSqliteRestore() {
        val rows = listOf(
            BillOccurrenceEntity(1, bill.id, "2026-12-10", bill.amount_cents, original_due_date = "2026-12-10"),
            BillOccurrenceEntity(2, bill.id, "2026-12-10", bill.amount_cents, original_due_date = "2026-12-11"),
        )
        val failure = runCatching {
            CanonicalVaultMapper.buildSnapshot(
                ledgerBalanceCents = 0L, incomes = emptyList(), payments = listOf(bill),
                transactions = emptyList(), occurrences = rows, debts = emptyList(), updatedAtIso = "stamp",
            )
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message!!.contains("same due date"))
    }
}
