package com.montecarlo.ledger.adoption

import com.montecarlo.ledger.contract.ContractEvent
import com.montecarlo.ledger.processing.codePointOrder

/**
 * After expansion, date and sequence, assign the next independent draw by financial
 * characteristics. Equal rows consume separate draws but are interchangeable. Sort debits
 * before credits among signed corrections so a later credit cannot hide an intraday dip.
 * The JSON contract retains its original input order.
 */
internal val productEventOrder = compareBy<ContractEvent> { it.type == "adjustment" }
    .thenComparator { a, b ->
        if (a.type == "adjustment" || a.type == "income") a.amountCents.compareTo(b.amountCents)
        else b.amountCents.compareTo(a.amountCents)
    }
    .thenBy(codePointOrder) { it.category.orEmpty() }
    // Delay only scheduled pay. A posted deposit tied on date and amount must keep its own draw.
    .thenBy { it.type == "income" && it.id?.startsWith("transaction-") == true }
    .thenBy(codePointOrder) { it.name.orEmpty() }
