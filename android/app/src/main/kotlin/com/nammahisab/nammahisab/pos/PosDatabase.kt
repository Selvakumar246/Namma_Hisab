package com.nammahisab.nammahisab.pos

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Dao
interface InventoryDao {
    @Query("SELECT * FROM inventory_items ORDER BY id ASC")
    fun getAll(): List<InventoryItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertAll(items: List<InventoryItemEntity>)

    @Update
    fun update(item: InventoryItemEntity)

    @Query("DELETE FROM inventory_items WHERE id = :id")
    fun deleteById(id: Long)

    @Query("SELECT COUNT(*) FROM inventory_items")
    fun count(): Int

    @Query("DELETE FROM inventory_items")
    fun deleteAll()
}

@Dao
interface TransactionDao {
    @Query("SELECT * FROM transactions ORDER BY timestampMs DESC, id DESC LIMIT 100")
    fun getRecent(): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE dayKey = :dayKey ORDER BY timestampMs DESC, id DESC")
    fun getForDay(dayKey: String): List<TransactionEntity>

    @Query("SELECT * FROM transactions ORDER BY timestampMs DESC, id DESC LIMIT 1")
    fun getLatest(): TransactionEntity?

    @Insert
    fun insert(tx: TransactionEntity): Long

    @Insert
    fun insertAll(txs: List<TransactionEntity>)

    @Query("DELETE FROM transactions WHERE id = :id")
    fun deleteById(id: Long)

    @Query("DELETE FROM transactions")
    fun deleteAll()
}

@Dao
interface CreditDao {
    @Query("SELECT * FROM credit_customers ORDER BY balanceRupees DESC, displayName ASC")
    fun getAll(): List<CreditCustomerEntity>

    @Query("SELECT * FROM credit_customers WHERE normalizedKey = :key LIMIT 1")
    fun findByKey(key: String): CreditCustomerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(customer: CreditCustomerEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertAll(customers: List<CreditCustomerEntity>)

    @Query("DELETE FROM credit_customers")
    fun deleteAll()
}

@Database(
    entities = [InventoryItemEntity::class, TransactionEntity::class, CreditCustomerEntity::class],
    version = 1,
    exportSchema = false
)
abstract class PosRoomDatabase : RoomDatabase() {
    abstract fun inventoryDao(): InventoryDao
    abstract fun transactionDao(): TransactionDao
    abstract fun creditDao(): CreditDao

    companion object {
        @Volatile
        private var INSTANCE: PosRoomDatabase? = null

        fun getInstance(context: Context): PosRoomDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    PosRoomDatabase::class.java,
                    "nammahisab_pos.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}

interface PosStore {
    fun getInventory(): List<InventoryItemEntity>
    fun getTransactions(): List<TransactionEntity>
    fun getCredits(): List<CreditCustomerEntity>
    fun getTodayMetrics(): PosMetrics
    fun getSnapshot(): PosSnapshot
    fun recordSale(draft: PendingSaleDraft, paymentMode: String): TransactionEntity
    fun restockItem(itemId: Long, addedQty: Int, summary: String): InventoryItemEntity?
    fun addOrUpdateStockItem(
        name: String,
        costPriceRupees: Int,
        sellPriceRupees: Int,
        stockQty: Int,
        minStockThreshold: Int = 5,
        aliases: String = ""
    ): InventoryItemEntity
    fun removeInventoryItem(itemId: Long): InventoryItemEntity?
    fun settleCredit(customerName: String, paidRupees: Int?): CreditCustomerEntity?
    fun deleteLastBill(): TransactionEntity?
    fun clearAllAndReseed()
}

class RoomPosRepository(private val context: Context) : PosStore {
    private val db = PosRoomDatabase.getInstance(context)

    init {
        ensureSeeded()
    }

    private fun todayKey(nowMs: Long = System.currentTimeMillis()): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))
    }

    @Synchronized
    fun ensureSeeded() {
        val invDao = db.inventoryDao()
        if (invDao.count() > 0) return

        val now = System.currentTimeMillis()
        val day = todayKey(now)
        db.runInTransaction {
            if (invDao.count() > 0) return@runInTransaction
            seedInitialCatalogAndSales(now, day)
        }
    }

    private fun seedInitialCatalogAndSales(now: Long, day: String) {
        db.inventoryDao().insertAll(
            listOf(
                InventoryItemEntity(
                    name = "Tea",
                    aliases = "tea,chai,chaha,cha,tee,teas",
                    costPriceRupees = 5,
                    sellPriceRupees = 15,
                    stockQty = 40,
                    minStockThreshold = 10
                ),
                InventoryItemEntity(
                    name = "Bun",
                    aliases = "bun,buns,ban,bread bun",
                    costPriceRupees = 6,
                    sellPriceRupees = 10,
                    stockQty = 12,
                    minStockThreshold = 10
                ),
                InventoryItemEntity(
                    name = "Coffee",
                    aliases = "coffee,coffees,kaapi,kapi,cofee",
                    costPriceRupees = 8,
                    sellPriceRupees = 20,
                    stockQty = 25,
                    minStockThreshold = 8
                ),
                InventoryItemEntity(
                    name = "Tea Powder Packet",
                    aliases = "tea powder packet,tea powder,tea packets,tea packet,powder packet,patti",
                    costPriceRupees = 90,
                    sellPriceRupees = 120,
                    stockQty = 4,
                    minStockThreshold = 6
                )
            )
        )

        // 4 initial sales totaling exact Rs 340 revenue, Rs 195 profit, and Rs 80 credit for Ramesh
        db.transactionDao().insertAll(
            listOf(
                TransactionEntity(
                    summary = "4 Tea, 2 Bun • Ramesh",
                    itemsDesc = "4x Tea, 2x Bun",
                    totalRupees = 80,
                    profitRupees = 48,
                    paymentMode = "CREDIT",
                    customerName = "Ramesh",
                    timestampMs = now - 3 * 3600_000L,
                    dayKey = day
                ),
                TransactionEntity(
                    summary = "6 Tea",
                    itemsDesc = "6x Tea",
                    totalRupees = 90,
                    profitRupees = 60,
                    paymentMode = "CASH",
                    customerName = "",
                    timestampMs = now - 2 * 3600_000L,
                    dayKey = day
                ),
                TransactionEntity(
                    summary = "4 Coffee",
                    itemsDesc = "4x Coffee",
                    totalRupees = 80,
                    profitRupees = 48,
                    paymentMode = "UPI",
                    customerName = "",
                    timestampMs = now - 3600_000L,
                    dayKey = day
                ),
                TransactionEntity(
                    summary = "5 Tea, 1 Special",
                    itemsDesc = "5x Tea, 1x Special",
                    totalRupees = 90,
                    profitRupees = 39,
                    paymentMode = "CASH",
                    customerName = "",
                    timestampMs = now - 1800_000L,
                    dayKey = day
                )
            )
        )

        db.creditDao().upsert(
            CreditCustomerEntity(
                normalizedKey = "ramesh",
                displayName = "Ramesh",
                balanceRupees = 80,
                updatedAtMs = now - 3 * 3600_000L
            )
        )
    }

    override fun getInventory(): List<InventoryItemEntity> = db.inventoryDao().getAll()

    override fun getTransactions(): List<TransactionEntity> = db.transactionDao().getRecent()

    override fun getCredits(): List<CreditCustomerEntity> = db.creditDao().getAll()

    override fun getTodayMetrics(): PosMetrics {
        val day = todayKey()
        val todayTx = db.transactionDao().getForDay(day)
        var rev = 0
        var profit = 0
        var cash = 0
        var upi = 0
        for (tx in todayTx) {
            if (tx.paymentMode in setOf("CASH", "UPI", "CREDIT")) {
                rev += tx.totalRupees
                profit += tx.profitRupees
            }
            when (tx.paymentMode) {
                "CASH", "SETTLEMENT" -> cash += tx.totalRupees
                "UPI" -> upi += tx.totalRupees
            }
        }
        val pendingCredit = db.creditDao().getAll().sumOf { it.balanceRupees.coerceAtLeast(0) }
        return PosMetrics(
            todayRevenue = rev,
            todayProfit = profit,
            cashTotal = cash,
            upiTotal = upi,
            pendingCreditTotal = pendingCredit
        )
    }

    override fun getSnapshot(): PosSnapshot = PosSnapshot(
        metrics = getTodayMetrics(),
        transactions = getTransactions(),
        inventory = getInventory(),
        credits = getCredits()
    )

    override fun recordSale(draft: PendingSaleDraft, paymentMode: String): TransactionEntity {
        val now = System.currentTimeMillis()
        val day = todayKey(now)
        val computedSell = draft.lines.sumOf { it.quantity * it.unitSellRupees }
        val total = draft.customTotalRupees ?: computedSell
        val totalCost = draft.lines.sumOf { it.quantity * it.unitCostRupees }
        val profit = if (draft.lines.isNotEmpty()) {
            (total - totalCost).coerceAtLeast(0)
        } else {
            (total * 0.45).toInt()
        }

        lateinit var inserted: TransactionEntity
        db.runInTransaction {
            val inventory = db.inventoryDao().getAll().associateBy { it.name.lowercase(Locale.ROOT) }
            for (line in draft.lines) {
                val item = inventory[line.itemName.lowercase(Locale.ROOT)] ?: continue
                db.inventoryDao().update(
                    item.copy(stockQty = (item.stockQty - line.quantity).coerceAtLeast(0))
                )
            }

            if (paymentMode == "CREDIT") {
                val cust = draft.customerName.ifBlank { "Walk-in Customer" }
                val key = cust.trim().lowercase(Locale.ROOT)
                val existing = db.creditDao().findByKey(key)
                val newBal = (existing?.balanceRupees ?: 0) + total
                db.creditDao().upsert(
                    CreditCustomerEntity(
                        normalizedKey = key,
                        displayName = existing?.displayName ?: cust,
                        balanceRupees = newBal,
                        updatedAtMs = now
                    )
                )
            }

            val itemsDesc = if (draft.lines.isNotEmpty()) {
                draft.lines.joinToString(", ") { "${it.quantity}x ${it.itemName}" }
            } else {
                "Custom sale"
            }
            val tx = TransactionEntity(
                summary = draft.summary,
                itemsDesc = itemsDesc,
                totalRupees = total,
                profitRupees = profit,
                paymentMode = paymentMode,
                customerName = draft.customerName,
                timestampMs = now,
                dayKey = day
            )
            val id = db.transactionDao().insert(tx)
            inserted = tx.copy(id = id)
        }
        return inserted
    }

    override fun restockItem(itemId: Long, addedQty: Int, summary: String): InventoryItemEntity? {
        val now = System.currentTimeMillis()
        val day = todayKey(now)
        var updated: InventoryItemEntity? = null
        db.runInTransaction {
            val item = db.inventoryDao().getAll().firstOrNull { it.id == itemId } ?: return@runInTransaction
            val next = item.copy(stockQty = item.stockQty + addedQty)
            db.inventoryDao().update(next)
            updated = next
            db.transactionDao().insert(
                TransactionEntity(
                    summary = summary,
                    itemsDesc = "+${addedQty}x ${item.name}",
                    totalRupees = 0,
                    profitRupees = 0,
                    paymentMode = "RESTOCK",
                    customerName = "",
                    timestampMs = now,
                    dayKey = day
                )
            )
        }
        return updated
    }

    override fun settleCredit(customerName: String, paidRupees: Int?): CreditCustomerEntity? {
        val now = System.currentTimeMillis()
        val day = todayKey(now)
        val key = customerName.trim().lowercase(Locale.ROOT)
        var result: CreditCustomerEntity? = null
        db.runInTransaction {
            val existing = db.creditDao().findByKey(key) ?: return@runInTransaction
            val settledAmount = (paidRupees ?: existing.balanceRupees).coerceAtMost(existing.balanceRupees)
            if (settledAmount <= 0) return@runInTransaction
            val remaining = (existing.balanceRupees - settledAmount).coerceAtLeast(0)
            val updated = existing.copy(balanceRupees = remaining, updatedAtMs = now)
            db.creditDao().upsert(updated)
            result = updated
            db.transactionDao().insert(
                TransactionEntity(
                    summary = "${existing.displayName} paid ₹$settledAmount",
                    itemsDesc = "Credit settlement",
                    totalRupees = settledAmount,
                    profitRupees = 0,
                    paymentMode = "SETTLEMENT",
                    customerName = existing.displayName,
                    timestampMs = now,
                    dayKey = day
                )
            )
        }
        return result
    }

    override fun deleteLastBill(): TransactionEntity? {
        var deleted: TransactionEntity? = null
        db.runInTransaction {
            val latest = db.transactionDao().getLatest() ?: return@runInTransaction
            db.transactionDao().deleteById(latest.id)
            if (latest.paymentMode == "CREDIT" && latest.customerName.isNotBlank()) {
                val key = latest.customerName.trim().lowercase(Locale.ROOT)
                val existing = db.creditDao().findByKey(key)
                if (existing != null) {
                    db.creditDao().upsert(
                        existing.copy(
                            balanceRupees = (existing.balanceRupees - latest.totalRupees).coerceAtLeast(0),
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
                }
            }
            deleted = latest
        }
        return deleted
    }

    override fun clearAllAndReseed() {
        db.runInTransaction {
            db.transactionDao().deleteAll()
            db.creditDao().deleteAll()
            db.inventoryDao().deleteAll()
            val now = System.currentTimeMillis()
            seedInitialCatalogAndSales(now, todayKey(now))
        }
    }

    override fun addOrUpdateStockItem(
        name: String,
        costPriceRupees: Int,
        sellPriceRupees: Int,
        stockQty: Int,
        minStockThreshold: Int,
        aliases: String
    ): InventoryItemEntity {
        val canonicalName = MenuVocabulary.canonicalizeItemName(name)
        val trimmedName = canonicalName.ifBlank { name.trim() }
        val aliasStr = MenuVocabulary.aliasesForItem(trimmedName, aliases)
        lateinit var saved: InventoryItemEntity
        db.runInTransaction {
            val existing = db.inventoryDao().getAll().firstOrNull {
                it.name.equals(trimmedName, ignoreCase = true)
            }
            if (existing != null) {
                val mergedAliases = MenuVocabulary.aliasesForItem(trimmedName, "${existing.aliases},$aliasStr")
                val updated = existing.copy(
                    aliases = mergedAliases,
                    costPriceRupees = if (costPriceRupees > 0) costPriceRupees else existing.costPriceRupees,
                    sellPriceRupees = if (sellPriceRupees > 0) sellPriceRupees else existing.sellPriceRupees,
                    stockQty = existing.stockQty + stockQty.coerceAtLeast(0),
                    minStockThreshold = minStockThreshold.coerceAtLeast(0)
                )
                db.inventoryDao().update(updated)
                saved = updated
            } else {
                val entity = InventoryItemEntity(
                    name = trimmedName,
                    aliases = aliasStr,
                    costPriceRupees = costPriceRupees.coerceAtLeast(0),
                    sellPriceRupees = sellPriceRupees.coerceAtLeast(0),
                    stockQty = stockQty.coerceAtLeast(0),
                    minStockThreshold = minStockThreshold.coerceAtLeast(0)
                )
                db.inventoryDao().insertAll(listOf(entity))
                saved = db.inventoryDao().getAll().firstOrNull {
                    it.name.equals(trimmedName, ignoreCase = true)
                } ?: entity
            }
        }
        return saved
    }

    override fun removeInventoryItem(itemId: Long): InventoryItemEntity? {
        var removed: InventoryItemEntity? = null
        db.runInTransaction {
            val existing = db.inventoryDao().getAll().firstOrNull { it.id == itemId } ?: return@runInTransaction
            db.inventoryDao().deleteById(itemId)
            removed = existing
        }
        return removed
    }

    fun addInventoryItem(
        name: String,
        costPrice: Int,
        sellPrice: Int,
        stockQty: Int,
        minStock: Int,
        aliases: String
    ) {
        addOrUpdateStockItem(name, costPrice, sellPrice, stockQty, minStock, aliases)
    }

    fun updateInventoryItem(
        id: Int,
        name: String,
        costPrice: Int,
        sellPrice: Int,
        stockQty: Int,
        minStock: Int
    ) {
        val item = db.inventoryDao().getAll().firstOrNull { it.id == id.toLong() } ?: return
        db.inventoryDao().update(
            item.copy(
                name = name.trim(),
                costPriceRupees = costPrice,
                sellPriceRupees = sellPrice,
                stockQty = stockQty,
                minStockThreshold = minStock
            )
        )
    }

    fun deleteInventoryItem(id: Int): Boolean {
        return removeInventoryItem(id.toLong()) != null
    }
}
