package com.montecarlo.ledger.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.montecarlo.ledger.adoption.ContractScenarioBridge
import com.montecarlo.ledger.contract.ContractEngine
import com.montecarlo.ledger.contract.ContractRunner
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuarterlyVaultRoundTripTest {
    private val stamp = "2027-02-01T00:00:00Z"

    // Python 2.3 export. January was paid as Water, then the bill was renamed and April moved.
    private val snapshot = """
        {
          "version":"2.3", "updated_at":"$stamp", "current_balance_cents":38000,
          "incomes":[], "liabilities":[],
          "payments":[
            {"id":1,"name":"Utility","amount_cents":12000,"due_day":null,"recurrence":"Quarterly",
             "due_date":"2027-01-31","is_auto_withdraw":true}
          ],
          "transactions":[
            {"id":1,"amount_cents":50000,"category":"Opening","type":"Adjustment",
             "date":"2027-01-01","description":"Opening"},
            {"id":2,"amount_cents":-12000,"category":"Bills","type":"Expense",
             "date":"2027-01-31","description":"Water"}
          ],
          "bill_occurrences":[
            {"id":1,"payment_id":1,"due_date":"2027-01-31","paid":true,"transaction_id":2,
             "original_due_date":"2027-01-31","is_user_modified":false},
            {"id":2,"payment_id":1,"due_date":"2027-05-02","paid":false,"transaction_id":null,
             "original_due_date":"2027-04-30","is_user_modified":true}
          ]
        }
    """.trimIndent()

    @Test
    fun paidAndMovedSlotsSurviveReopenReimportAndFailedReplacements() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "quarterly-vault-round-trip"
        suspend fun <T> withDatabase(block: suspend (AppDatabase) -> T): T {
            val db = Room.databaseBuilder(context, AppDatabase::class.java, name).build()
            return try {
                block(db)
            } finally {
                db.close()
            }
        }

        context.deleteDatabase(name)
        try {
            withDatabase { db -> LedgerRepository(db).restoreCrossPlatformVaultJson(snapshot) }
            val exported = withDatabase { db ->
                val repo = LedgerRepository(db)
                val saved = assertHousehold(repo)
                repo.restoreCrossPlatformVaultJson(saved)
                assertEquals(saved, assertHousehold(repo))

                // A real but unrelated transaction cannot settle January, even with unchanged cash.
                val invalid = JSONObject(snapshot)
                invalid.getJSONArray("bill_occurrences").getJSONObject(0).put("transaction_id", 1)
                val failure = runCatching { repo.restoreCrossPlatformVaultJson(invalid.toString()) }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException && failure.message.orEmpty().contains("settling transaction"))
                assertEquals(saved, repo.exportCrossPlatformVaultJson(stamp))

                // Exercise rollback after the wipe and first inserts, separately from input rejection.
                withContext(Dispatchers.IO) {
                    db.openHelper.writableDatabase.execSQL(
                        """CREATE TRIGGER abort_moved_slot BEFORE INSERT ON bill_occurrences
                           WHEN NEW.due_date = '2027-05-02'
                           BEGIN SELECT RAISE(ABORT, 'forced moved slot failure'); END""",
                    )
                }
                val replacement = JSONObject(snapshot)
                replacement.getJSONArray("payments").getJSONObject(0).put("name", "Replacement")
                val interrupted = runCatching { repo.restoreCrossPlatformVaultJson(replacement.toString()) }
                    .exceptionOrNull()
                assertTrue(
                    "The forced write failure must be reached, got $interrupted",
                    generateSequence(interrupted) { it.cause }.any { it.message.orEmpty().contains("forced moved slot failure") },
                )
                saved
            }
            withDatabase { db -> assertEquals(exported, assertHousehold(LedgerRepository(db))) }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private suspend fun assertHousehold(repo: LedgerRepository): String {
        val json = repo.exportCrossPlatformVaultJson(stamp)
        val restored = JSONObject(json)
        assertEquals("2.3", restored.getString("version"))
        assertEquals(38_000L, restored.getLong("current_balance_cents"))
        assertEquals(38_000L, repo.getBankBalanceCents())
        val bill = restored.getJSONArray("payments").getJSONObject(0)
        assertEquals(1, bill.get("id"))
        assertEquals("Utility", bill.getString("name"))
        assertEquals("Quarterly", bill.getString("recurrence"))
        assertEquals("2027-01-31", bill.getString("due_date"))

        val transactions = restored.getJSONArray("transactions")
        assertEquals(2, transactions.length())
        val settlement = (0 until transactions.length()).map { transactions.getJSONObject(it) }.single { it.get("id") == 2 }
        assertEquals("Water", settlement.getString("description"))
        assertEquals(-12_000L, settlement.getLong("amount_cents"))
        val slots = restored.getJSONArray("bill_occurrences")
        assertEquals(2, slots.length())
        val paid = slots.getJSONObject(0)
        val moved = slots.getJSONObject(1)
        assertEquals(1, paid.get("id"))
        assertEquals(1, paid.get("payment_id"))
        assertEquals("2027-01-31", paid.getString("original_due_date"))
        assertTrue(paid.getBoolean("paid"))
        assertEquals(settlement.get("id"), paid.get("transaction_id"))
        assertEquals(2, moved.get("id"))
        assertEquals(1, moved.get("payment_id"))
        assertEquals("2027-04-30", moved.getString("original_due_date"))
        assertEquals("2027-05-02", moved.getString("due_date"))
        assertTrue(moved.getBoolean("is_user_modified"))
        assertFalse(moved.getBoolean("paid"))
        assertTrue(moved.isNull("transaction_id"))

        val scenario = ContractScenarioBridge.build(
            ContractScenarioBridge.Inputs(
                startingBalanceCents = repo.getBankBalanceCents(),
                asOf = LocalDate.of(2027, 2, 1),
                horizonDays = 181,
                incomes = repo.allIncome.first(),
                payments = repo.allPayments.first(),
                transactions = repo.allTransactions.first(),
                billOccurrences = repo.allBillOccurrences.first(),
                debts = repo.allDebts.first(),
            ),
        )
        assertEquals(
            listOf("2027-05-02" to -12_000L, "2027-07-31" to -12_000L),
            ContractEngine.inWindowBaseEvents(scenario).map { it.date.toString() to it.amountCents },
        )
        assertEquals(14_000L, ContractRunner.run(scenario).forecast.endingBalanceCents)
        return json
    }
}
