package com.nammahisab.nammahisab.pos

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.Locale

@Entity(tableName = "inventory_items")
data class InventoryItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val aliases: String, // comma-separated lowercase aliases
    val costPriceRupees: Int,
    val sellPriceRupees: Int,
    val stockQty: Int,
    val minStockThreshold: Int
)

@Entity(tableName = "transactions")
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val summary: String,
    val itemsDesc: String,
    val totalRupees: Int,
    val profitRupees: Int,
    val paymentMode: String, // CASH, UPI, CREDIT, SETTLEMENT, RESTOCK
    val customerName: String = "",
    val timestampMs: Long,
    val dayKey: String
)

@Entity(tableName = "credit_customers")
data class CreditCustomerEntity(
    @PrimaryKey val normalizedKey: String,
    val displayName: String,
    val balanceRupees: Int,
    val updatedAtMs: Long
)

data class MenuPreset(
    val canonicalName: String,
    val aliases: List<String>
)

/**
 * Canonical vocabulary and phonetic/multilingual aliases for 25 South Indian Tiffin/Mess items
 * plus common catalog items so voice stock addition and billing recognize spoken dishes accurately.
 */
object MenuVocabulary {
    // Ordered longest-first for multi-word items before single-word items (e.g. "lemon tea" before "tea")
    val PRESETS: List<MenuPreset> = listOf(
        MenuPreset("Filter Coffee", listOf("filter coffee", "filter kaapi", "filter cofee", "madras coffee")),
        MenuPreset("Lemon Tea", listOf("lemon tea", "lemontea", "nimbu chai", "lemon chai", "லெமன் டீ", "लेमन टी", "ಲೆಮನ್ ಟೀ")),
        MenuPreset("Badam Milk", listOf("badam milk", "badham milk", "badam", "பாதாம் பால்", "बादाम दूध", "ಬಾದಾಮ್ ಹಾಲು")),
        MenuPreset("Lemon Rice", listOf("lemon rice", "elumichai sadam", "chitranna", "லெமன் ரைஸ்", "எலுமிச்சை சாதம்", "लेमन राइस", "ಲೆಮನ್ ರೈಸ್")),
        MenuPreset("Tomato Rice", listOf("tomato rice", "thakkali sadam", "தக்காளி சாதம்", "டொமேட்டோ ரைஸ்", "टोमैटो राइस", "ಟೊಮ್ಯಾಟೊ ರೈಸ್")),
        MenuPreset("Curd Rice", listOf("curd rice", "thayir sadam", "dahi chawal", "mosaranna", "தயிர் சாதம்", "கர்ட் ரைಸ್", "कर्ड राइस", "ಮೊಸರನ್ನ")),
        MenuPreset("Buttermilk", listOf("buttermilk", "butter milk", "moru", "mor", "chaas", "chas", "majjige", "மோர்", "छाछ", "ಮಜ್ಜಿಗೆ")),
        MenuPreset("Vadapav", listOf("vadapav", "vada pav", "wada pav", "vadapaav", "வடாபாவ்", "वड़ापाव", "ವಡಾಪಾವ್")),
        MenuPreset("Tea Powder Packet", listOf("tea powder packet", "tea powder", "tea packets", "tea packet", "powder packet", "patti")),
        MenuPreset("Idli", listOf("idli", "idly", "idle", "idlee", "idili", "itli", "italy", "edli", "edly", "idlis", "இட்லி", "इडली", "ಇಡ್ಲಿ")),
        MenuPreset("Vada", listOf("vada", "vadai", "wada", "vade", "medu vada", "medhu vada", "ulundu vadai", "வடை", "वड़ा", "ವಡೆ")),
        MenuPreset("Dosa", listOf("dosa", "dosai", "dhosa", "thosai", "dose", "those", "masala dosa", "plain dosa", "தோசை", "தோசா", "डोसा", "ದೋಸೆ")),
        MenuPreset("Poori", listOf("poori", "puri", "pori", "poori masala", "puri bhaji", "பூரி", "पूरी", "ಪೂರಿ")),
        MenuPreset("Pongal", listOf("pongal", "ven pongal", "pongul", "pungal", "pongall", "பொங்கல்", "पोंगल", "ಪೊಂಗಲ್")),
        MenuPreset("Upma", listOf("upma", "uppuma", "uppittu", "kichadi", "khichadi", "khichdi", "உப்புமா", "उपमा", "ಉಪ್ಪಿಟ್ಟು")),
        MenuPreset("Bonda", listOf("bonda", "mysore bonda", "potato bonda", "aloo bonda", "bunda", "போண்டா", "बोंडा", "ಬೋಂಡಾ")),
        MenuPreset("Appam", listOf("appam", "aappam", "vellayappam", "apam", "ஆப்பம்", "अप्पम", "ಅಪ್ಪಂ")),
        MenuPreset("Puttu", listOf("puttu", "pittu", "ragi puttu", "rice puttu", "புட்டு", "पुट्टू", "ಪುಟ್ಟು")),
        MenuPreset("Parotta", listOf("parotta", "parota", "paratha", "porotta", "barotta", "kerala parotta", "பரோட்டா", "पराठा", "ಪರೋಟಾ")),
        MenuPreset("Bajji", listOf("bajji", "bhajji", "baji", "bhaji", "chili bajji", "banana bajji", "பஜ்ஜி", "भज्जी", "ಬಜ್ಜಿ")),
        MenuPreset("Samosa", listOf("samosa", "samoosa", "somosa", "samusa", "சமோசா", "समोसा", "ಸಮೋಸಾ")),
        MenuPreset("Puff", listOf("puff", "puffs", "veg puff", "egg puff", "paf", "பஃப்", "பப்ஸ்", "पफ", "ಪಫ್")),
        MenuPreset("Coffee", listOf("coffee", "coffees", "kaapi", "kapi", "cofee", "copy", "koffee", "காபி", "காஃபி", "कॉफी", "ಕಾಫಿ")),
        MenuPreset("Tea", listOf("tea", "chai", "chaha", "chay", "cha", "tee", "teas", "டீ", "தேநீர்", "चाय", "ಟೀ")),
        MenuPreset("Meals", listOf("meals", "meal", "full meals", "thali", "சாப்பாடு", "மீல்ஸ்", "थाली", "मील्स", "ಊಟ", "ಮೀಲ್ಸ್")),
        MenuPreset("Biryani", listOf("biryani", "biriyani", "briyani", "chicken biryani", "veg biryani", "பிரியாணி", "बिरयानी", "ಬಿರಿಯಾನಿ")),
        MenuPreset("Bun", listOf("bun", "buns", "ban", "bread bun", "பன்", "बन", "ಬನ್"))
    )

    fun findPreset(raw: String): MenuPreset? {
        val norm = raw.trim().lowercase(Locale.ROOT)
        if (norm.isBlank()) return null
        // 1. Exact alias hit (longest presets first)
        for (p in PRESETS) {
            if (p.canonicalName.lowercase(Locale.ROOT) == norm || p.aliases.any { it == norm }) {
                return p
            }
        }
        // 2. Contains alias hit for multi-word phrases
        for (p in PRESETS) {
            if (p.aliases.any { it.length >= 3 && norm.contains(it) }) {
                return p
            }
        }
        // 3. Single-word fuzzy distance match (e.g. "idlee", "dosa", "baji", "samoza")
        if (' ' !in norm && norm.length >= 3) {
            val maxDist = if (norm.length >= 5) 2 else 1
            var bestPreset: MenuPreset? = null
            var bestDist = Int.MAX_VALUE
            for (p in PRESETS) {
                for (a in p.aliases) {
                    if (' ' in a || a.length < 3 || !a.all { it in 'a'..'z' }) continue
                    val d = levenshtein(norm, a)
                    if (d <= maxDist && d < bestDist) {
                        bestDist = d
                        bestPreset = p
                    }
                }
            }
            return bestPreset
        }
        return null
    }

    fun canonicalizeItemName(raw: String): String {
        val cleaned = raw.trim()
        if (cleaned.isBlank()) return ""
        findPreset(cleaned)?.let { return it.canonicalName }
        return cleaned.split(Regex("""\s+"""))
            .filter { it.isNotBlank() }
            .joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(Locale.ROOT) } }
    }

    fun aliasesForItem(name: String, customAliases: String = ""): String {
        val set = LinkedHashSet<String>()
        set.add(name.trim().lowercase(Locale.ROOT))
        if (customAliases.isNotBlank()) {
            customAliases.split(",").map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotBlank() }.forEach { set.add(it) }
        }
        findPreset(name)?.aliases?.forEach { set.add(it) }
        return set.joinToString(",")
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                dp[j] = if (a[i - 1] == b[j - 1]) prev else 1 + minOf(prev, dp[j], dp[j - 1])
                prev = temp
            }
        }
        return dp[b.length]
    }
}

data class SaleLineInput(
    val itemName: String,
    val quantity: Int,
    val unitSellRupees: Int,
    val unitCostRupees: Int
)

data class PendingSaleDraft(
    val lines: List<SaleLineInput>,
    val customTotalRupees: Int?,
    val customerName: String,
    val summary: String
)

enum class StockAddStep {
    NAME,
    COST_PRICE,
    SELL_PRICE,
    STOCK_QTY
}

data class PendingStockAddition(
    val step: StockAddStep = StockAddStep.NAME,
    val itemName: String = "",
    val costPriceRupees: Int = 0,
    val sellPriceRupees: Int = 0,
    val addedCount: Int = 0
)

data class PosMetrics(
    val todayRevenue: Int,
    val todayProfit: Int,
    val cashTotal: Int,
    val upiTotal: Int,
    val pendingCreditTotal: Int
)

data class PosSnapshot(
    val metrics: PosMetrics,
    val transactions: List<TransactionEntity>,
    val inventory: List<InventoryItemEntity>,
    val credits: List<CreditCustomerEntity>
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "todayRevenue" to metrics.todayRevenue,
        "todayProfit" to metrics.todayProfit,
        "cashTotal" to metrics.cashTotal,
        "upiTotal" to metrics.upiTotal,
        "pendingCreditTotal" to metrics.pendingCreditTotal,
        "transactions" to transactions.map {
            mapOf(
                "id" to it.id,
                "summary" to it.summary,
                "itemsDesc" to it.itemsDesc,
                "totalRupees" to it.totalRupees,
                "profitRupees" to it.profitRupees,
                "paymentMode" to it.paymentMode,
                "customerName" to it.customerName,
                "timestampMs" to it.timestampMs,
                "dayKey" to it.dayKey
            )
        },
        "inventory" to inventory.map {
            mapOf(
                "id" to it.id,
                "name" to it.name,
                "costPriceRupees" to it.costPriceRupees,
                "sellPriceRupees" to it.sellPriceRupees,
                "stockQty" to it.stockQty,
                "minStockThreshold" to it.minStockThreshold,
                "isLowStock" to (it.stockQty <= it.minStockThreshold)
            )
        },
        "credits" to credits.filter { it.balanceRupees > 0 }.map {
            mapOf(
                "name" to it.displayName,
                "balanceRupees" to it.balanceRupees,
                "updatedAtMs" to it.updatedAtMs
            )
        }
    )
}
