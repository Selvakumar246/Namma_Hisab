package com.nammahisab.nammahisab.pos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class FakePosStore : PosStore {
    private val items = mutableListOf(
        InventoryItemEntity(1L, "Tea", "tea,chai,chaha,cha,tee,teas", 5, 15, 40, 10),
        InventoryItemEntity(2L, "Bun", "bun,buns,ban,bread bun", 6, 10, 12, 10),
        InventoryItemEntity(3L, "Coffee", "coffee,coffees,kaapi,kapi,cofee", 8, 20, 25, 8),
        InventoryItemEntity(4L, "Tea Powder Packet", "tea powder packet,tea powder,tea packets,tea packet,powder packet,patti", 90, 120, 4, 6)
    )
    private val txs = mutableListOf(
        TransactionEntity(1L, "4 Tea, 2 Bun • Ramesh", "4x Tea, 2x Bun", 80, 48, "CREDIT", "Ramesh", 1000L, "2026-11-29"),
        TransactionEntity(2L, "6 Tea", "6x Tea", 90, 60, "CASH", "", 2000L, "2026-11-29"),
        TransactionEntity(3L, "4 Coffee", "4x Coffee", 80, 48, "UPI", "", 3000L, "2026-11-29"),
        TransactionEntity(4L, "5 Tea, 1 Special", "5x Tea, 1x Special", 90, 39, "CASH", "", 4000L, "2026-11-29")
    )
    private val credits = mutableMapOf(
        "ramesh" to CreditCustomerEntity("ramesh", "Ramesh", 80, 1000L)
    )
    private var nextTxId = 5L

    override fun getInventory(): List<InventoryItemEntity> = items.toList()
    override fun getTransactions(): List<TransactionEntity> = txs.reversed()
    override fun getCredits(): List<CreditCustomerEntity> = credits.values.toList()

    override fun getTodayMetrics(): PosMetrics {
        val rev = txs.filter { it.paymentMode in setOf("CASH", "UPI", "CREDIT") }.sumOf { it.totalRupees }
        val profit = txs.filter { it.paymentMode in setOf("CASH", "UPI", "CREDIT") }.sumOf { it.profitRupees }
        val cash = txs.filter { it.paymentMode in setOf("CASH", "SETTLEMENT") }.sumOf { it.totalRupees }
        val upi = txs.filter { it.paymentMode == "UPI" }.sumOf { it.totalRupees }
        val cred = credits.values.sumOf { it.balanceRupees }
        return PosMetrics(rev, profit, cash, upi, cred)
    }

    override fun getSnapshot(): PosSnapshot = PosSnapshot(getTodayMetrics(), getTransactions(), getInventory(), getCredits())

    override fun recordSale(draft: PendingSaleDraft, paymentMode: String): TransactionEntity {
        val computed = draft.lines.sumOf { it.quantity * it.unitSellRupees }
        val total = draft.customTotalRupees ?: computed
        val cost = draft.lines.sumOf { it.quantity * it.unitCostRupees }
        val profit = if (draft.lines.isNotEmpty()) (total - cost).coerceAtLeast(0) else (total * 0.45).toInt()
        for (line in draft.lines) {
            val idx = items.indexOfFirst { it.name.equals(line.itemName, ignoreCase = true) }
            if (idx >= 0) {
                items[idx] = items[idx].copy(stockQty = (items[idx].stockQty - line.quantity).coerceAtLeast(0))
            }
        }
        if (paymentMode == "CREDIT" && draft.customerName.isNotBlank()) {
            val k = draft.customerName.lowercase(Locale.ROOT)
            val prev = credits[k]?.balanceRupees ?: 0
            credits[k] = CreditCustomerEntity(k, draft.customerName, prev + total, 5000L)
        }
        val tx = TransactionEntity(
            id = nextTxId++,
            summary = draft.summary,
            itemsDesc = draft.lines.joinToString(", ") { "${it.quantity}x ${it.itemName}" },
            totalRupees = total,
            profitRupees = profit,
            paymentMode = paymentMode,
            customerName = draft.customerName,
            timestampMs = 5000L,
            dayKey = "2026-11-29"
        )
        txs.add(tx)
        return tx
    }

    override fun restockItem(itemId: Long, addedQty: Int, summary: String): InventoryItemEntity? {
        val idx = items.indexOfFirst { it.id == itemId }
        if (idx < 0) return null
        items[idx] = items[idx].copy(stockQty = items[idx].stockQty + addedQty)
        return items[idx]
    }

    override fun addOrUpdateStockItem(
        name: String,
        costPriceRupees: Int,
        sellPriceRupees: Int,
        stockQty: Int,
        minStockThreshold: Int,
        aliases: String
    ): InventoryItemEntity {
        val existingIdx = items.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        if (existingIdx >= 0) {
            val updated = items[existingIdx].copy(
                costPriceRupees = if (costPriceRupees > 0) costPriceRupees else items[existingIdx].costPriceRupees,
                sellPriceRupees = if (sellPriceRupees > 0) sellPriceRupees else items[existingIdx].sellPriceRupees,
                stockQty = items[existingIdx].stockQty + stockQty
            )
            items[existingIdx] = updated
            return updated
        }
        val created = InventoryItemEntity(
            id = (items.maxOfOrNull { it.id } ?: 0L) + 1L,
            name = name,
            aliases = aliases.ifBlank { name.lowercase(Locale.ROOT) },
            costPriceRupees = costPriceRupees,
            sellPriceRupees = sellPriceRupees,
            stockQty = stockQty,
            minStockThreshold = minStockThreshold
        )
        items.add(created)
        return created
    }

    override fun removeInventoryItem(itemId: Long): InventoryItemEntity? {
        val idx = items.indexOfFirst { it.id == itemId }
        if (idx < 0) return null
        return items.removeAt(idx)
    }

    override fun settleCredit(customerName: String, paidRupees: Int?): CreditCustomerEntity? {
        val k = customerName.lowercase(Locale.ROOT)
        val cur = credits[k] ?: return null
        val paid = (paidRupees ?: cur.balanceRupees).coerceAtMost(cur.balanceRupees)
        val next = cur.copy(balanceRupees = cur.balanceRupees - paid)
        credits[k] = next
        return next
    }

    override fun deleteLastBill(): TransactionEntity? {
        if (txs.isEmpty()) return null
        return txs.removeAt(txs.lastIndex)
    }

    override fun clearAllAndReseed() {
        txs.clear()
        credits.clear()
    }
}

class ConversationalPosEngineTest {
    @Test
    fun answersCasualRevenueAndProfitQuestions() {
        val engine = ConversationalPosEngine(FakePosStore())
        val res = engine.processUtterance("How much did I make today?")
        assertTrue(res.spokenReply.contains("340"))
        assertTrue(res.spokenReply.contains("195"))
    }

    @Test
    fun parsesMultilingualNumbersAndScripts() {
        val engine = ConversationalPosEngine(FakePosStore())
        assertEquals("2 tea", engine.normalizeText("दो चाय"))
        assertEquals("2 tea 1 bun cash", engine.normalizeText("eradu tea ondu bun cash"))
    }

    @Test
    fun autoPricesCasualSaleAndAsksClarificationForPaymentMode() {
        val store = FakePosStore()
        val engine = ConversationalPosEngine(store)
        val step1 = engine.processUtterance("Ramesh took two tea and one bun")
        assertTrue(step1.awaitingClarification)
        assertTrue(step1.spokenReply.contains("40"))
        assertTrue(step1.spokenReply.contains("Cash or UPI", ignoreCase = true))
        assertFalse(step1.spokenReply.contains("credit", ignoreCase = true))

        val step2 = engine.processUtterance("udhari")
        assertFalse(step2.awaitingClarification)
        assertTrue(step2.dbUpdated)
        assertEquals(120, store.getTodayMetrics().pendingCreditTotal)
    }

    @Test
    fun appliesSelfCorrectionRestockSettlementAndPinGuard() {
        val store = FakePosStore()
        val engine = ConversationalPosEngine(store)

        val corrected = engine.processUtterance("two tea no wait three coffee gpay")
        assertTrue(corrected.dbUpdated)
        assertEquals(140, store.getTodayMetrics().upiTotal)

        val restock = engine.processUtterance("Added 50 tea packets")
        assertTrue(restock.dbUpdated)
        assertEquals(54, store.getInventory().first { it.name == "Tea Powder Packet" }.stockQty)

        val settle = engine.processUtterance("Ramesh paid 50")
        assertTrue(settle.dbUpdated)
        assertEquals(30, store.getTodayMetrics().pendingCreditTotal)

        val delAsk = engine.processUtterance("delete last bill")
        assertTrue(delAsk.requiresPin)
        val badPin = engine.verifyPinAndExecute("0000")
        assertFalse(badPin.dbUpdated)

        engine.processUtterance("delete last bill")
        val goodPin = engine.verifyPinAndExecute("1234")
        assertTrue(goodPin.dbUpdated)
    }

    @Test
    fun confirmsSellWithAddedSupportsCasualGreetingsTopSalesStockWizardAndRemoval() {
        val store = FakePosStore()
        val engine = ConversationalPosEngine(store)

        val sale = engine.processUtterance("2 coffee cash")
        assertTrue(sale.dbUpdated)
        assertTrue(sale.spokenReply.contains("added", ignoreCase = true))
        assertTrue(sale.spokenReply.contains("40"))

        val greet = engine.processUtterance("Hello Hisab")
        assertTrue(greet.spokenReply.contains("NammaHisab"))
        assertFalse(greet.spokenReply.startsWith("I heard:", ignoreCase = true))

        val top = engine.processUtterance("which product has more sales")
        assertTrue(top.spokenReply.contains("Tea"))

        // Multi-turn continuous stock addition
        val s1 = engine.processUtterance("add items in stock")
        assertTrue(s1.awaitingClarification)
        val s2 = engine.processUtterance("Dosa")
        assertTrue(s2.awaitingClarification)
        val s3 = engine.processUtterance("25")
        assertTrue(s3.awaitingClarification)
        val s4 = engine.processUtterance("50")
        assertTrue(s4.awaitingClarification)
        val s5 = engine.processUtterance("30")
        assertTrue(s5.dbUpdated)
        assertTrue(s5.awaitingClarification) // stays open for next item
        assertTrue(store.getInventory().any { it.name.equals("Dosa", ignoreCase = true) && it.sellPriceRupees == 50 })

        val sStop = engine.processUtterance("stop")
        assertFalse(sStop.awaitingClarification)

        val remove = engine.processUtterance("remove product Dosa")
        assertTrue(remove.dbUpdated)
        assertFalse(store.getInventory().any { it.name.equals("Dosa", ignoreCase = true) })
    }

    @Test
    fun understandsTamilPhrasingAndSpeaksTanglishWhenSelected() {
        val store = FakePosStore()
        val engine = ConversationalPosEngine(store).apply { responseLanguage = "ta" }

        val dosa = engine.processUtterance("dosa 50 rupees add paniko")
        assertTrue(dosa.awaitingClarification)
        assertTrue(dosa.spokenReply.contains("50"))
        assertTrue(dosa.spokenReply.contains("rooba"))
        assertFalse(dosa.spokenReply.contains("kadana", ignoreCase = true))

        val mode = engine.processUtterance("cash")
        assertTrue(mode.dbUpdated)
        assertTrue(mode.spokenReply.contains("added"))

        val unknown = engine.processUtterance("xyzzy blurb")
        assertTrue(unknown.isUnrecognized)
        assertEquals("", unknown.spokenReply)

        // Verify 25 South Indian Tiffin/Mess menu canonicalization (e.g. phonetic mishearing + chai -> Tea)
        val w1 = engine.processUtterance("add items in stock")
        assertTrue(w1.awaitingClarification)
        val w2 = engine.processUtterance("Italy") // Whisper often hears "Idli" as "Italy"
        assertTrue(w2.spokenReply.contains("Idli"))
        engine.processUtterance("10")
        engine.processUtterance("20")
        val w5 = engine.processUtterance("50")
        assertTrue(w5.dbUpdated)
        assertTrue(store.getInventory().any { it.name == "Idli" })
        engine.processUtterance("stop")

        val idliSale = engine.processUtterance("2 idli cash")
        assertTrue(idliSale.dbUpdated)

        // Verify spaced Whisper variants of Cash / UPI work cleanly on clarification
        val pending = engine.processUtterance("2 idli")
        assertTrue(pending.awaitingClarification)
        val upiFollow = engine.processUtterance("U P I")
        assertFalse(upiFollow.awaitingClarification)
        assertTrue(upiFollow.dbUpdated)

        assertEquals("Idli", MenuVocabulary.canonicalizeItemName("இட்லி"))
        assertEquals("Tea", MenuVocabulary.canonicalizeItemName("chai"))
        assertEquals("Lemon Tea", MenuVocabulary.canonicalizeItemName("lemon tea"))
        assertEquals("Curd Rice", MenuVocabulary.canonicalizeItemName("thayir sadam"))
    }

    @Test
    fun chatterWordsAndBareHisabNeverAutoTriggerItemsOrGreeting() {
        val store = FakePosStore()
        val engine = ConversationalPosEngine(store)
        val initialTxCount = store.getTransactions().size

        for (noise in listOf("but", "see", "ten", "sun", "run", "okay", "yes", "this is a very good thing to do")) {
            val res = engine.processUtterance(noise)
            assertFalse("'$noise' must never stay awaiting clarification", res.awaitingClarification)
            assertFalse("'$noise' must never write to DB", res.dbUpdated)
            assertEquals("'$noise' must never speak items", "", res.spokenReply)
        }
        assertEquals(initialTxCount, store.getTransactions().size)

        val bareHisab = engine.processUtterance("Hey Hisab")
        assertFalse(bareHisab.handled)
        assertEquals("", bareHisab.spokenReply)
    }
}
