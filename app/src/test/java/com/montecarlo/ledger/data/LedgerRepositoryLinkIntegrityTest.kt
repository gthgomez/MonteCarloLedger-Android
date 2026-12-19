package com.montecarlo.ledger.data

import android.content.Context
import com.montecarlo.ledger.adoption.ContractScenarioBridge
import com.montecarlo.ledger.contract.ContractEngine
import com.montecarlo.ledger.contract.ContractException
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Restore-time and repository-time integrity checks for bill links and debt links.
 *
 * The encrypted Android backup predates the canonical-vault checks. These tests pin the
 * fail-closed subset that is now shared: malformed exact links, duplicate original slots and
 * duplicate active debt links. Legacy dangling links stay repairable.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LedgerRepositoryLinkIntegrityTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: LedgerRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AppDatabase::class.java,
        ).allowMainThreadQueries().build()
        repo = LedgerRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun snapshot(
        payments: List<PaymentEntity> = emptyList(),
        transactions: List<TransactionEntity> = emptyList(),
        occurrences: List<BillOccurrenceEntity> = emptyList(),
        debts: List<DebtEntity> = emptyList(),
    ) = LedgerBackupSnapshot(
        schemaVersion = 6,
        exportedAtIso = "2026-11-20T09:00:00",
        bankBalanceCents = 0L,
        isBalanceReconciled = false,
        onboardingProgress = OnboardingProgress(),
        incomes = emptyList(),
        payments = payments,
        transactions = transactions,
        billOccurrences = occurrences,
        debts = debts,
    )

    private fun monthlyPayment(id: Int = 1, amountCents: Long = 10_000L, active: Int = 1) =
        PaymentEntity(
            id = id,
            name = "Synthetic card bill",
            amount_cents = amountCents,
            frequency = "Monthly",
            day_of_month = 15,
            next_date = "2026-03-15",
            is_active = active,
        )

    private fun occurrence(
        id: Int = 1,
        paymentId: Int = 1,
        amountCents: Long = 10_000L,
        paid: Boolean = true,
        transactionId: Int? = null,
        dueDate: String = "2026-03-15",
        originalDueDate: String? = dueDate,
        modified: Boolean = false,
    ) = BillOccurrenceEntity(
        id = id,
        payment_id = paymentId,
        due_date = dueDate,
        amount_cents = amountCents,
        is_paid = if (paid) 1 else 0,
        transaction_id = transactionId,
        created_at = "2026-03-01T00:00:00",
        original_due_date = originalDueDate,
        is_user_modified = if (modified) 1 else 0,
    )

    private fun expense(id: Int, amountCents: Long = 10_000L) =
        TransactionEntity(
            id = id,
            description = "Synthetic settlement",
            amount_cents = -amountCents,
            date = "2026-03-15",
            type = "expense",
            category = "bills",
        )

    @Test
    fun restoreRejectsUnpaidOccurrenceLinkedToExistingTransactionAndLeavesLedgerIntact() = runBlocking {
        repo.setBankBalance(50_000L)
        repo.insertIncome(
            IncomeEntity(
                name = "Existing salary",
                amount_cents = 100_000L,
                frequency = "Monthly",
                day_of_month = 1,
                next_date = "2026-12-01",
            )
        )

        val failure = runCatching {
            repo.restoreBackup(
                snapshot(
                    payments = listOf(monthlyPayment()),
                    transactions = listOf(expense(20)),
                    occurrences = listOf(occurrence(paid = false, transactionId = 20)),
                )
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals(50_000L, repo.getBankBalanceCents())
        assertEquals("Existing salary", repo.allIncome.first().single().name)
    }

    @Test
    fun restoreRejectsExistingTransactionWithWrongAmount() = runBlocking {
        val failure = runCatching {
            repo.restoreBackup(
                snapshot(
                    payments = listOf(monthlyPayment()),
                    transactions = listOf(expense(20, amountCents = 9_999L)),
                    occurrences = listOf(occurrence(transactionId = 20)),
                )
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message!!.contains("amount"))
        assertTrue(repo.allBillOccurrences.first().isEmpty())
    }

    @Test
    fun restoreRejectsExistingTransactionWithWrongType() = runBlocking {
        val failure = runCatching {
            repo.restoreBackup(
                snapshot(
                    payments = listOf(monthlyPayment()),
                    transactions = listOf(
                        TransactionEntity(
                            id = 20,
                            description = "Not an expense",
                            amount_cents = 10_000L,
                            date = "2026-03-15",
                            type = "income",
                        )
                    ),
                    occurrences = listOf(occurrence(transactionId = 20)),
                )
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message!!.contains("Expense"))
        assertTrue(repo.allBillOccurrences.first().isEmpty())
    }

    @Test
    fun restoreRepairsPaidOccurrenceWhoseTransactionIsGenuinelyMissing() = runBlocking {
        repo.restoreBackup(
            snapshot(
                payments = listOf(monthlyPayment()),
                occurrences = listOf(occurrence(transactionId = 999)),
            )
        )

        val restored = repo.allBillOccurrences.first().single()
        assertEquals(0, restored.is_paid)
        assertNull(restored.transaction_id)
    }

    @Test
    fun restoreRejectsDuplicateOriginalSlotsForTheSameBill() = runBlocking {
        val failure = runCatching {
            repo.restoreBackup(
                snapshot(
                    payments = listOf(monthlyPayment()),
                    occurrences = listOf(
                        occurrence(
                            id = 1,
                            paid = false,
                            dueDate = "2026-03-20",
                            originalDueDate = "2026-03-15",
                            modified = true,
                        ),
                        occurrence(
                            id = 2,
                            paid = false,
                            dueDate = "2026-03-25",
                            originalDueDate = "2026-03-15",
                            modified = true,
                        ),
                    ),
                )
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message!!.contains("duplicate bill occurrence"))
        assertTrue(repo.allBillOccurrences.first().isEmpty())
    }

    @Test
    fun restoreRejectsOneTransactionSettlingTwoBillSlots() = runBlocking {
        val failure = runCatching {
            repo.restoreBackup(
                snapshot(
                    payments = listOf(monthlyPayment()),
                    transactions = listOf(expense(20)),
                    occurrences = listOf(
                        occurrence(
                            id = 1,
                            transactionId = 20,
                            dueDate = "2026-03-15",
                            originalDueDate = "2026-03-15",
                        ),
                        occurrence(
                            id = 2,
                            transactionId = 20,
                            dueDate = "2026-04-15",
                            originalDueDate = "2026-04-15",
                        ),
                    ),
                )
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message!!.contains("multiple bill occurrences"))
        assertTrue(repo.allBillOccurrences.first().isEmpty())
    }

    @Test
    fun restoreKeepsMovedLinkAndHistoricalSettledAmountWhenTemplateWasEdited() = runBlocking {
        repo.restoreBackup(
            snapshot(
                payments = listOf(monthlyPayment(amountCents = 10_000L)),
                transactions = listOf(expense(20, amountCents = 15_000L)),
                occurrences = listOf(
                    occurrence(
                        amountCents = 15_000L,
                        transactionId = 20,
                        dueDate = "2026-03-20",
                        originalDueDate = "2026-03-15",
                        modified = true,
                    )
                ),
            )
        )

        val restored = repo.allBillOccurrences.first().single()
        assertEquals("2026-03-20", restored.due_date)
        assertEquals("2026-03-15", restored.original_due_date)
        assertEquals(15_000L, restored.amount_cents)
        assertEquals(1, restored.is_paid)
        assertEquals(20, restored.transaction_id)
        val exported = org.json.JSONObject(repo.exportCrossPlatformVaultJson("2026-11-20T09:00:00Z"))
        assertEquals("2.3", exported.getString("version"))
        assertEquals(15_000L, exported.getJSONArray("bill_occurrences").getJSONObject(0).getLong("amount_cents"))
        assertEquals(restored, repo.allBillOccurrences.first().single())
    }

    @Test
    fun restoreAndPortableExportLeaveAGeneratedAmountUnpinned() = runBlocking {
        repo.restoreBackup(
            snapshot(
                payments = listOf(monthlyPayment(amountCents = 12_000L)),
                occurrences = listOf(occurrence(amountCents = 10_000L, paid = false)),
            )
        )

        val restored = repo.allBillOccurrences.first().single()
        assertEquals(10_000L, restored.amount_cents)
        assertEquals(0, restored.has_amount_override)

        val exported = org.json.JSONObject(repo.exportCrossPlatformVaultJson("2026-11-20T09:00:00Z"))
        assertTrue(!exported.getJSONArray("bill_occurrences").getJSONObject(0).has("amount_cents"))
    }

    @Test
    fun vaultRoundTripRetainsMovedSkippedSlotWithoutCreatingCash() = runBlocking {
        repo.restoreBackup(
            snapshot(
                payments = listOf(monthlyPayment()),
                occurrences = listOf(
                    occurrence(
                        paid = false,
                        dueDate = "2026-03-20",
                        originalDueDate = "2026-03-15",
                        modified = true,
                    )
                ),
            )
        )
        repo.skipBillOccurrence(1)
        // Neither the original slot nor cash should change after the schedule
        // amount is edited. The closed marker's original amount is not needed.
        repo.updatePayment(monthlyPayment(amountCents = 12_000L))
        val stamp = "2026-11-20T09:00:00Z"
        val exported = repo.exportCrossPlatformVaultJson(stamp)
        repo.restoreCrossPlatformVaultJson(exported)
        val restored = repo.allBillOccurrences.first().single()
        assertEquals("2026-03-15", restored.original_due_date)
        assertEquals("2026-03-20", restored.due_date)
        assertEquals(1, restored.is_paid)
        assertNull(restored.transaction_id)
        assertTrue(repo.allTransactions.first().isEmpty())
        assertEquals(exported, repo.exportCrossPlatformVaultJson(stamp))
    }

    @Test
    fun linkedBillCannotBeEditedToAnUnsupportedScheduleUntilUnlinked() = runBlocking {
        val bill = monthlyPayment()
        repo.insertPayment(bill)
        val original = debt(bill.id)
        val debtId = repo.insertDebt(original)
        val weekly = bill.copy(frequency = "Weekly", day_of_month = null)

        val failure = runCatching { repo.updatePayment(weekly) }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("linked to an active debt"))
        assertEquals(bill, repo.allPayments.first().single())

        repo.updateDebt(original.copy(id = debtId, linkedPaymentId = null))
        repo.updatePayment(weekly)
        assertEquals(weekly, repo.allPayments.first().single())
    }

    @Test
    fun editingMissingDebtDoesNotReportSuccess() = runBlocking {
        val failure = runCatching {
            repo.updateDebt(debt(link = null).copy(id = 99L))
        }.exceptionOrNull()
        assertEquals("This debt no longer exists.", failure?.message)
    }

    @Test
    fun restoreRejectsDuplicateActiveDebtLinks() = runBlocking {
        val failure = runCatching {
            repo.restoreBackup(
                snapshot(
                    payments = listOf(monthlyPayment()),
                    debts = listOf(
                        DebtEntity(
                            name = "Active card",
                            balanceCents = 50_000L,
                            aprBasisPoints = 1_800,
                            minimumPaymentCents = 1_000L,
                            dueDayOfMonth = 15,
                            linkedPaymentId = 1,
                            isActive = true,
                        ),
                        DebtEntity(
                            name = "Second active card",
                            balanceCents = 20_000L,
                            aprBasisPoints = 900,
                            minimumPaymentCents = 500L,
                            dueDayOfMonth = 15,
                            linkedPaymentId = 1,
                            isActive = true,
                        ),
                    ),
                )
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message!!.contains("multiple active debts"))
        assertTrue(repo.allDebts.first().isEmpty())
    }

    @Test
    fun restoreAllowsOneArchivedDebtToShareAnActiveLink() = runBlocking {
        repo.restoreBackup(
            snapshot(
                payments = listOf(monthlyPayment()),
                debts = listOf(
                    DebtEntity(
                        name = "Active card",
                        balanceCents = 50_000L,
                        aprBasisPoints = 1_800,
                        minimumPaymentCents = 1_000L,
                        dueDayOfMonth = 15,
                        linkedPaymentId = 1,
                        isActive = true,
                    ),
                    DebtEntity(
                        name = "Archived card",
                        balanceCents = 0L,
                        aprBasisPoints = 0,
                        minimumPaymentCents = 0L,
                        dueDayOfMonth = 15,
                        linkedPaymentId = 1,
                        isActive = false,
                    ),
                ),
            )
        )

        assertEquals(2, repo.allDebts.first().size)
    }

    private suspend fun insertBill(
        frequency: String,
        dayOfMonth: Int?,
        nextDate: String = "2026-03-15",
        active: Int = 1,
    ): PaymentEntity {
        val payment = PaymentEntity(
            name = "Synthetic bill $frequency",
            amount_cents = 10_000L,
            frequency = frequency,
            day_of_month = dayOfMonth,
            next_date = nextDate,
            is_active = active,
        )
        val id = db.paymentDao().insert(payment)
        return payment.copy(id = id.toInt())
    }

    private fun debt(link: Int?, active: Boolean = true, name: String = "Synthetic debt") = DebtEntity(
        name = name,
        balanceCents = 50_000L,
        aprBasisPoints = 1_800,
        minimumPaymentCents = 1_000L,
        dueDayOfMonth = 15,
        linkedPaymentId = link,
        isActive = active,
    )

    @Test
    fun insertDebtRejectsAnActiveLinkToAWeeklyBill() = runBlocking {
        val weekly = insertBill(frequency = "Weekly", dayOfMonth = null)

        val failure = runCatching { repo.insertDebt(debt(weekly.id)) }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(repo.allDebts.first().isEmpty())
    }

    @Test
    fun insertDebtRejectsMonthlyBillWithoutDueDayAndInactiveBill() = runBlocking {
        val noAnchor = insertBill(frequency = "Monthly", dayOfMonth = null)
        val inactive = insertBill(frequency = "Monthly", dayOfMonth = 15, active = 0)

        assertTrue(runCatching { repo.insertDebt(debt(noAnchor.id)) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { repo.insertDebt(debt(inactive.id)) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(repo.allDebts.first().isEmpty())
    }

    @Test
    fun insertDebtAcceptsMonthlyAndDatedOneTimeLinkAnchors() = runBlocking {
        val monthly = insertBill(frequency = "Monthly", dayOfMonth = 15)
        val oneTime = insertBill(frequency = "One-time", dayOfMonth = null, nextDate = "2026-03-20")

        repo.insertDebt(debt(monthly.id, name = "Monthly debt"))
        repo.insertDebt(debt(oneTime.id, name = "One-time debt"))

        assertEquals(2, repo.allDebts.first().size)
    }

    @Test
    fun insertDebtRejectsASecondActiveLinkToTheSameBill() = runBlocking {
        val monthly = insertBill(frequency = "Monthly", dayOfMonth = 15)
        repo.insertDebt(debt(monthly.id, name = "First"))

        val failure = runCatching {
            repo.insertDebt(debt(monthly.id, name = "Second"))
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message!!.contains("already linked"))
        assertEquals(1, repo.allDebts.first().size)
    }

    @Test
    fun insertDebtAllowsAnArchivedDebtToReuseAnActiveLink() = runBlocking {
        val monthly = insertBill(frequency = "Monthly", dayOfMonth = 15)
        repo.insertDebt(debt(monthly.id, active = true, name = "Active"))
        repo.insertDebt(debt(monthly.id, active = false, name = "Archived"))

        assertEquals(2, repo.allDebts.first().size)
    }

    @Test
    fun updateDebtKeepsAnUnchangedLegacyUnsupportedLinkEditable() = runBlocking {
        val weekly = insertBill(frequency = "Weekly", dayOfMonth = null)
        val legacy = debt(weekly.id, name = "Legacy debt")
        val id = db.debtDao().insert(legacy)

        repo.updateDebt(legacy.copy(id = id, name = "Renamed legacy debt"))

        assertEquals("Renamed legacy debt", repo.allDebts.first().single().name)
    }

    @Test
    fun updateDebtRejectsActivatingAnUnsupportedLegacyLink() = runBlocking {
        val weekly = insertBill(frequency = "Weekly", dayOfMonth = null)
        val legacy = debt(weekly.id, active = false, name = "Legacy debt")
        val id = db.debtDao().insert(legacy)

        val failure = runCatching {
            repo.updateDebt(legacy.copy(id = id, isActive = true))
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertFalse(repo.allDebts.first().single().isActive)
    }

    @Test
    fun updateDebtRejectsMovingOntoABillAlreadyLinkedToAnotherActiveDebt() = runBlocking {
        val firstBill = insertBill(frequency = "Monthly", dayOfMonth = 10)
        val secondBill = insertBill(frequency = "Monthly", dayOfMonth = 20)
        repo.insertDebt(debt(firstBill.id, name = "First"))
        val secondId = repo.insertDebt(debt(secondBill.id, name = "Second"))

        val failure = runCatching {
            repo.updateDebt(debt(firstBill.id, name = "Second").copy(id = secondId))
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals(
            secondBill.id,
            repo.allDebts.first().single { it.id == secondId }.linkedPaymentId,
        )
    }

    @Test
    fun updateTransactionRejectsStaleExpectedOriginal() = runBlocking {
        repo.insertTransaction(
            TransactionEntity(
                description = "Original",
                amount_cents = 1_000L,
                date = "2026-11-10",
                type = "income",
            )
        )
        val original = repo.allTransactions.first().single()
        repo.updateTransaction(original.copy(description = "Current"))

        val failure = runCatching {
            repo.updateTransaction(
                original.copy(description = "Stale edit"),
                expectedOriginal = original,
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals("Current", repo.allTransactions.first().single().description)
    }

    @Test
    fun deleteTransactionRejectsStaleExpectedOriginalAndStaysIdempotentWhenMissing() = runBlocking {
        repo.insertTransaction(
            TransactionEntity(
                description = "Original",
                amount_cents = 1_000L,
                date = "2026-11-10",
                type = "income",
            )
        )
        val original = repo.allTransactions.first().single()
        repo.updateTransaction(original.copy(description = "Current"))
        val current = repo.allTransactions.first().single()

        val staleFailure = runCatching {
            repo.deleteTransaction(current, expectedOriginal = original)
        }.exceptionOrNull()
        assertTrue(staleFailure is IllegalArgumentException)
        assertNotNull(db.transactionDao().getById(original.id))

        repo.deleteTransaction(current, expectedOriginal = current)
        assertNull(db.transactionDao().getById(original.id))
        // A repeated delete with the same expected snapshot stays a no-op, not an error.
        repo.deleteTransaction(current, expectedOriginal = current)
    }

    @Test
    fun restoresV23CustomScheduleAndOccurrenceAmountOverrideWithoutChangingIds() = runBlocking {
        val json = """
            {
              "version":"2.3","updated_at":"stamp","current_balance_cents":-1700,
              "incomes":[],
              "payments":[{"id":7,"name":"Custom bill","amount_cents":2500,"recurrence":"Custom","due_date":"2026-12-10","interval_days":45,"is_auto_withdraw":false},{"id":8,"name":"Monthly debt payment","amount_cents":2000,"recurrence":"Monthly","due_day":10,"due_date":"2026-12-10","is_auto_withdraw":false}],
              "transactions":[{"id":30,"amount_cents":-1700,"category":"bills","type":"Expense","date":"2026-12-10","description":"Settled amount"}],
              "bill_occurrences":[{"id":99,"payment_id":7,"due_date":"2026-12-10","paid":true,"transaction_id":30,"original_due_date":"2026-12-10","is_user_modified":false,"amount_cents":1700}],
              "liabilities":[{"id":"debt-41","name":"Linked debt","balance_cents":50000,"apr_basis_points":1200,"min_payment_cents":1000,"kind":"credit_card","due_day_of_month":10,"is_active":true,"linked_payment_id":8}]
            }
        """.trimIndent()

        repo.restoreCrossPlatformVaultJson(json)

        val payment = db.paymentDao().getById(7)!!
        assertEquals("Custom", payment.frequency)
        assertEquals(45, payment.interval_days)
        val occurrence = db.billOccurrenceDao().getById(99)!!
        assertEquals(1_700L, occurrence.amount_cents)
        assertEquals(30, occurrence.transaction_id)
        assertEquals(8, db.debtDao().getAll().first().single().linkedPaymentId)
        assertEquals("99", org.json.JSONObject(repo.exportCrossPlatformVaultJson("stamp"))
            .getJSONArray("bill_occurrences").getJSONObject(0).getString("id"))
    }

    @Test
    fun v22RejectsV23OccurrenceAmountExtensionBeforeReplacingRows() = runBlocking {
        db.paymentDao().insert(monthlyPayment())
        val json = """
            {
              "version":"2.2","updated_at":"stamp","current_balance_cents":0,
              "incomes":[],"payments":[],"transactions":[],
              "bill_occurrences":[{"id":"1","payment_id":"1","due_date":"2026-03-15","paid":false,"amount_cents":10000}],
              "liabilities":[]
            }
        """.trimIndent()
        val failure = runCatching { repo.restoreCrossPlatformVaultJson(json) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("Synthetic card bill", db.paymentDao().getById(1)?.name)
    }

    @Test
    fun reschedulePreservesNativeAmountAndAllowsCoincidentNativeDestination() = runBlocking {
        db.paymentDao().insert(monthlyPayment())
        val moved = occurrence(
            id = 10, amountCents = 12_345L, paid = false,
            dueDate = "2026-03-15", originalDueDate = "2026-03-15", modified = false,
        )
        val destination = occurrence(
            id = 11, amountCents = 10_000L, paid = false,
            dueDate = "2026-03-20", originalDueDate = "2026-03-20", modified = false,
        )
        db.billOccurrenceDao().insert(moved)
        db.billOccurrenceDao().insert(destination)

        repo.rescheduleBillOccurrence(10, "2026-03-20")
        val saved = db.billOccurrenceDao().getById(10)!!
        assertEquals("2026-03-20", saved.due_date)
        assertEquals("2026-03-15", saved.original_due_date)
        assertEquals(12_345L, saved.amount_cents)
    }

    @Test
    fun vaultAmountOverrideSurvivesRefreshAndForecastsExactlyOnce() = runBlocking {
        val due = java.time.LocalDate.now().plusDays(10)
        val payment = PaymentEntity(
            id = 31, name = "Rent", amount_cents = 5_000L, frequency = "One-time",
            day_of_month = null, next_date = due.toString(),
        )
        db.paymentDao().insert(payment)
        db.billOccurrenceDao().insert(
            BillOccurrenceEntity(
                id = 32, payment_id = payment.id, due_date = due.toString(), amount_cents = 2_000L,
                is_paid = 0, original_due_date = due.toString(), is_user_modified = 0,
                has_amount_override = 1,
            ),
        )

        val exported = org.json.JSONObject(repo.exportCrossPlatformVaultJson("2026-11-28T00:00:00Z"))
        assertEquals("2.3", exported.getString("version"))
        assertEquals(2_000L, exported.getJSONArray("bill_occurrences").getJSONObject(0).getLong("amount_cents"))

        repo.restoreCrossPlatformVaultJson(exported.toString())
        repo.syncBillOccurrences()

        val restoredPayment = repo.allPayments.first().single()
        val restoredOccurrence = repo.allBillOccurrences.first().single()
        assertEquals(2_000L, restoredOccurrence.amount_cents)
        assertEquals(1, restoredOccurrence.has_amount_override)
        val events = com.montecarlo.ledger.processing.TimelineService.generateTimeline(
            emptyList(), listOf(restoredPayment), java.time.LocalDate.now(), 30,
            listOf(restoredOccurrence),
        ).filter { it.type == "bill" && it.date == due }
        assertEquals(1, events.size)
        assertEquals(2_000L, events.single().amount_cents)
    }

    @Test
    fun deletingBillWithPaidHistoryFailsWithoutRemovingItsReceipt() = runBlocking {
        val payment = monthlyPayment()
        db.paymentDao().insert(payment)
        db.transactionDao().insert(expense(20))
        db.billOccurrenceDao().insert(
            occurrence(
                id = 21,
                paymentId = payment.id,
                amountCents = payment.amount_cents,
                transactionId = 20,
                paid = true,
            ),
        )

        val failure = runCatching { repo.deletePayment(payment) }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertNotNull(db.paymentDao().getById(payment.id))
        assertNotNull(db.transactionDao().getById(20))
        assertEquals(20, db.billOccurrenceDao().getById(21)?.transaction_id)
        assertEquals(1, db.billOccurrenceDao().getById(21)?.is_paid)
    }

    @Test
    fun repeatedMarchRestoreAndReversalPreserveOriginalSlotAndSameNamedNeighbor() = runBlocking {
        val march = LocalDate.of(2026, 3, 1)
        val rent = monthlyPayment().copy(name = "Rent")
        suspend fun projectedDates(): List<String> {
            val scenario = ContractScenarioBridge.build(
                ContractScenarioBridge.Inputs(
                    startingBalanceCents = 0, asOf = march, incomes = emptyList(),
                    payments = repo.allPayments.first(), billOccurrences = repo.allBillOccurrences.first(),
                    horizonDays = 61,
                )
            )
            return ContractEngine.inWindowBaseEvents(scenario).map { it.date.toString() }
        }
        for (moved in listOf(false, true)) {
            repo.restoreBackup(snapshot(
                payments = listOf(rent, rent.copy(id = 2)),
                occurrences = listOf(occurrence(paid = false)),
            ))
            repo.setPlanningReserve(2_500L)
            if (moved) repo.rescheduleBillOccurrence(1, "2026-03-18")
            val paid = repo.payBillOccurrence(1)
            assertEquals(paid, repo.payBillOccurrence(1))
            val payload = repo.exportCrossPlatformVaultJson("2026-03-01T00:00:00Z")
            repeat(2) {
                repo = LedgerRepository(db)
                repo.restoreCrossPlatformVaultJson(payload)
                repo.syncBillOccurrences(march)
                assertEquals(2_500L, repo.balanceState.first().reserveCents)
                assertEquals(-10_000L, repo.allTransactions.first().single().amount_cents)
                assertEquals(listOf("2026-03-15", "2026-04-15", "2026-04-15"), projectedDates())
            }
            val debit = repo.allTransactions.first().single()
            repo.setBankBalance(-10_000L)
            repeat(2) { repo.deleteTransaction(debit) }
            assertEquals(0L, repo.getBankBalanceCents())
            assertTrue(repo.allTransactions.first().isEmpty())
            repo.syncBillOccurrences(march)
            assertEquals(
                listOf("2026-03-15", if (moved) "2026-03-18" else "2026-03-15", "2026-04-15", "2026-04-15"),
                projectedDates(),
            )
        }
    }

    @Test
    fun aStalePayTapCannotPostAfterSkipAndBalanceOverflowRollsBack() = runBlocking {
        repo.restoreBackup(snapshot(
            payments = listOf(monthlyPayment()),
            occurrences = listOf(occurrence(paid = false)),
        ))
        repo.setBankBalance(-Long.MAX_VALUE)
        assertTrue(runCatching { repo.payBillOccurrence(1) }.exceptionOrNull() is ContractException)
        assertEquals(0, repo.allBillOccurrences.first().single().is_paid)
        assertEquals(-Long.MAX_VALUE, repo.getBankBalanceCents())
        repo.skipBillOccurrence(1)
        assertTrue(runCatching { repo.payBillOccurrence(1) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(repo.allTransactions.first().isEmpty())
    }

    @Test
    fun concurrentStatementRetriesKeepLegitimateIdenticalChargesExactlyOncePerCopy() = runBlocking {
        repo.setBankBalance(50_000L)
        val statement = List(2) { expense(0) }
        List(3) { async(Dispatchers.IO) { repo.importTransactions(statement) } }.awaitAll()
        assertEquals(2, repo.allTransactions.first().size)
        repo.importTransactions(statement.map { it.copy(category = "rent") })
        assertEquals(2, repo.allTransactions.first().size)
        assertEquals(30_000L, repo.getBankBalanceCents())
    }
}
