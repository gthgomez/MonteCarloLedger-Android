package com.montecarlo.ledger.billing

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayRestoreTest {
    @Test fun verifyBeforeAckAndRetryAfterRestart() = runBlocking {
        val recorded = mutableSetOf<String>()
        var hasPlan: Boolean? = null
        val server = object : SubscriptionService {
            override suspend fun hasSubscription(subject: String) = hasPlan
            override suspend fun verifyAndRecord(subject: String, purchaseToken: String): Boolean {
                if (purchaseToken != "valid") return false
                recorded.add(purchaseToken)
                return true
            }
        }
        var attempts = 0
        val ack: suspend (String) -> Boolean = { check(it in recorded); ++attempts > 1 }
        val restore = PlayRestore(server, ack, true)
        fun order(token: String = "valid", paid: Boolean = true) =
            StorePurchase(token, paid, false, "a", listOf("ledger_plus"))
        assertFalse(restore.mayOffer("a"))
        hasPlan = true
        assertFalse(restore.mayOffer("a"))
        hasPlan = false
        assertTrue(restore.mayOffer("a"))
        assertEquals(Outcome.Disabled, PlayRestore(server, ack).process("a", order()))
        assertEquals(Outcome.Rejected, restore.process("b", order()))
        assertEquals(Outcome.Rejected, restore.process("a", order("bad")))
        assertEquals(Outcome.Pending, restore.process("a", order(paid = false)))
        assertEquals(0, attempts)
        assertEquals(Outcome.RetryAck, restore.process("a", order()))
        assertEquals(Outcome.Verified, PlayRestore(server, ack, true).process("a", order()))
        assertEquals(1, recorded.size)
    }

    @Test fun consentAndExistingWebPlanGuardAgainstDoubleSale() = runBlocking {
        val offer = PlayOffer("opaque_fixture_id", "P1Y", "USD", 39_990_000, "US$39.99")
        var plan: Boolean? = true
        val server = object : SubscriptionService {
            override suspend fun hasSubscription(subject: String) = plan
            override suspend fun verifyAndRecord(subject: String, purchaseToken: String) = false
        }
        val gate = PlayOfferGate(PlayRestore(server, { false }, true))
        var attempts = 0
        val start = { attempts++; Launch.Started }
        assertEquals(Launch.Blocked, gate.launch(offer, offer, start))
        plan = false
        assertEquals(Launch.Blocked, gate.launch(offer, null, start))
        assertEquals(Launch.Blocked, gate.launch(offer, offer.copy(period = "P1M"), start))
        assertEquals(Launch.Canceled, gate.launch(offer, offer) { Launch.Canceled })
        assertEquals(Launch.Started, gate.launch(offer, offer, start))
        assertEquals(Launch.Blocked, gate.launch(offer, offer, start))
        assertEquals(1, attempts)
        gate.finished()
        assertEquals(Launch.Failed, gate.launch(offer, offer) { Launch.Failed })
    }

    @Test fun downgradePreservesRecords() {
        for (key in listOf("export", "recovery", "readSaved", "purchase")) {
            assertTrue(Tiers.allows(key, false))
        }
        assertFalse(Tiers.allows("bank", true))
        assertFalse(Tiers.allows("weeklyReview", false))
        assertTrue(Tiers.allows("weeklyReview", true))
    }
}
