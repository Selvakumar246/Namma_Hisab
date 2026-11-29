package com.nammahisab.nammahisab.pos

import java.util.Locale
import kotlin.math.min

enum class PinActionType {
    DELETE_LAST_BILL,
    CLEAR_ALL_DATA
}

data class PosTurnResult(
    val handled: Boolean,
    val spokenReply: String,
    val cardTitle: String = "Assistant",
    val cardSubtitle: String = "",
    val awaitingClarification: Boolean = false,
    val requiresPin: Boolean = false,
    val dbUpdated: Boolean = false,
    val isUnrecognized: Boolean = false
)

/**
 * Deterministic + fuzzy-matching offline conversational POS engine for Indian shopkeepers.
 * Supports multilingual numerals/scripts (English, Tamil/Tanglish, Hindi/Hinglish, Kannada/Kanglish),
 * casual conversation, auto-pricing, interactive multi-turn stock registration, product removal,
 * top-selling analytics, mid-sentence self-corrections, and PIN-guarded deletion.
 */
class ConversationalPosEngine(
    private val store: PosStore,
    private val ownerPin: String = DEFAULT_OWNER_PIN
) {
    var responseLanguage: String = "en"

    companion object {
        const val DEFAULT_OWNER_PIN = "1234"

        private val SCRIPT_DIGIT_MAP = mapOf(
            // Devanagari ०-९
            '०' to '0', '१' to '1', '२' to '2', '३' to '3', '४' to '4',
            '५' to '5', '६' to '6', '७' to '7', '८' to '8', '९' to '9',
            // Kannada ೦-೯
            '೦' to '0', '೧' to '1', '೨' to '2', '೩' to '3', '೪' to '4',
            '೫' to '5', '೬' to '6', '೭' to '7', '೮' to '8', '೯' to '9',
            // Tamil ௦-௯
            '௦' to '0', '௧' to '1', '௨' to '2', '௩' to '3', '௪' to '4',
            '௫' to '5', '௬' to '6', '௭' to '7', '௮' to '8', '௯' to '9',
            // Telugu ౦-౯
            '౦' to '0', '౧' to '1', '౨' to '2', '౩' to '3', '౪' to '4',
            '౫' to '5', '౬' to '6', '౭' to '7', '౮' to '8', '౯' to '9',
            // Malayalam ൦-൯
            '൦' to '0', '൧' to '1', '൨' to '2', '൩' to '3', '൪' to '4',
            '൫' to '5', '൬' to '6', '൭' to '7', '൮' to '8', '൯' to '9',
            // Bengali ০-৯
            '০' to '0', '১' to '1', '২' to '2', '৩' to '3', '৪' to '4',
            '৫' to '5', '৬' to '6', '৭' to '7', '৮' to '8', '৯' to '9'
        )

        private val MULTILINGUAL_NUMBER_WORDS = mapOf(
            // English
            "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
            "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
            "eleven" to 11, "twelve" to 12, "fifteen" to 15, "twenty" to 20, "thirty" to 30,
            "forty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70, "eighty" to 80,
            "ninety" to 90, "hundred" to 100,
            // Hindi / Hinglish (Devanagari + Romanized)
            "एक" to 1, "दो" to 2, "तीन" to 3, "चार" to 4, "पांच" to 5, "पाँच" to 5,
            "छह" to 6, "सात" to 7, "आठ" to 8, "नौ" to 9, "दस" to 10,
            "पंद्रह" to 15, "बीस" to 20, "तीस" to 30, "चालीस" to 40, "पचास" to 50, "साठ" to 60, "सौ" to 100,
            "ek" to 1, "do" to 2, "teen" to 3, "char" to 4, "paanch" to 5, "panch" to 5,
            "chhah" to 6, "che" to 6, "saat" to 7, "aath" to 8, "nau" to 9, "das" to 10,
            "bees" to 20, "tees" to 30, "chalis" to 40, "pachas" to 50, "sau" to 100,
            // Kannada (Script + Romanized)
            "ಒಂದು" to 1, "ಎರಡು" to 2, "ಮೂರು" to 3, "ನಾಲ್ಕು" to 4, "ಐದು" to 5,
            "ಆರು" to 6, "ಏಳು" to 7, "ಎಂಟು" to 8, "ಒಂಬತ್ತು" to 9, "ಹತ್ತು" to 10,
            "ಇಪ್ಪತ್ತು" to 20, "ಮೂವತ್ತು" to 30, "ನಲವತ್ತು" to 40, "ಐವತ್ತು" to 50, "ನೂರು" to 100,
            "ondu" to 1, "eradu" to 2, "erdu" to 2, "mooru" to 3, "naalku" to 4, "aidu" to 5,
            "aaru" to 6, "elu" to 7, "entu" to 8, "ombattu" to 9, "hattu" to 10,
            "ippattu" to 20, "aivattu" to 50, "nooru" to 100,
            // Tamil (Script + Romanized)
            "ஒன்று" to 1, "ஒரு" to 1, "இரண்டு" to 2, "ரெண்டு" to 2, "மூன்று" to 3, "நான்கு" to 4, "ஐந்து" to 5,
            "ஆறு" to 6, "ஏழு" to 7, "எட்டு" to 8, "ஒன்பது" to 9, "பத்து" to 10,
            "பதினைந்து" to 15, "இருபது" to 20, "முப்பது" to 30, "நாற்பது" to 40, "ஐம்பது" to 50, "நூறு" to 100,
            "oru" to 1, "onnu" to 1, "rendu" to 2, "moonu" to 3, "naalu" to 4, "anju" to 5,
            "aaru" to 6, "ezhu" to 7, "ettu" to 8, "ombathu" to 9, "patthu" to 10, "pathu" to 10,
            "irupathu" to 20, "iruvathu" to 20, "muppathu" to 30, "naapathu" to 40, "aimbathu" to 50, "aimpathu" to 50, "nooru" to 100,
            // Telugu / Malayalam common
            "ఒకటి" to 1, "రెండు" to 2, "మూడు" to 3, "okati" to 1, "moodu" to 3,
            "ഒന്ന്" to 1, "രണ്ട്" to 2, "മൂന്ന്" to 3
        )

        private val SCRIPT_TERM_REPLACEMENTS = listOf(
            // Multi-word dishes first
            "லெமன் டீ" to "lemon tea", "लेमन टी" to "lemon tea", "ಲೆಮನ್ ಟೀ" to "lemon tea",
            "பாதாம் பால்" to "badam milk", "बादाम दूध" to "badam milk", "ಬಾದಾಮ್ ಹಾಲು" to "badam milk",
            "லெமன் ரைஸ்" to "lemon rice", "எலுமிச்சை சாதம்" to "lemon rice", "लेमन राइस" to "lemon rice", "ಲೆಮನ್ ರೈಸ್" to "lemon rice",
            "தக்காளி சாதம்" to "tomato rice", "டொமேட்டோ ரைஸ்" to "tomato rice", "टोमैटो राइस" to "tomato rice", "ಟೊಮ್ಯಾಟೊ ರೈಸ್" to "tomato rice",
            "தயிர் சாதம்" to "curd rice", "கர்ட் ரைಸ್" to "curd rice", "कर्ड राइस" to "curd rice", "ಮೊಸರನ್ನ" to "curd rice",
            "வடாபாவ்" to "vadapav", "वड़ापाव" to "vadapav", "ವಡಾಪಾವ್" to "vadapav",
            // Single-word dishes & beverages (25 South Indian Tiffin/Mess menu items)
            "चाय" to "tea", "टाय" to "tea", "ಟೀ" to "tea", "ಚಹಾ" to "tea", "டீ" to "tea", "தேநீர்" to "tea",
            "कॉफी" to "coffee", "ಕಾಫಿ" to "coffee", "காபி" to "coffee", "காஃபி" to "coffee",
            "बन" to "bun", "ಬನ್" to "bun", "பன்" to "bun",
            "डोसा" to "dosa", "ದೋಸೆ" to "dosa", "தோசை" to "dosa", "தோசா" to "dosa",
            "इडली" to "idli", "ಇಡ್ಲಿ" to "idli", "இட்லி" to "idli",
            "वड़ा" to "vada", "ವಡೆ" to "vada", "வடை" to "vada",
            "पूरी" to "poori", "ಪೂರಿ" to "poori", "பூரி" to "poori",
            "पोंगल" to "pongal", "ಪೊಂಗಲ್" to "pongal", "பொங்கல்" to "pongal",
            "उपमा" to "upma", "ಉಪ್ಪಿಟ್ಟು" to "upma", "உப்புமா" to "upma",
            "बोंडा" to "bonda", "ಬೋಂಡಾ" to "bonda", "போண்டா" to "bonda",
            "अप्पम" to "appam", "ಅಪ್ಪಂ" to "appam", "ஆப்பம்" to "appam",
            "पुट्टू" to "puttu", "ಪುಟ್ಟು" to "puttu", "புட்டு" to "puttu",
            "पराठा" to "parotta", "ಪರೋಟಾ" to "parotta", "பரோட்டா" to "parotta",
            "भज्जी" to "bajji", "ಬಜ್ಜಿ" to "bajji", "பஜ்ஜி" to "bajji",
            "समोसा" to "samosa", "ಸಮೋಸಾ" to "samosa", "சமோசா" to "samosa",
            "पफ" to "puff", "ಪಫ್" to "puff", "பஃப்" to "puff", "பப்ஸ்" to "puff",
            "छाछ" to "buttermilk", "ಮಜ್ಜಿಗೆ" to "buttermilk", "மோர்" to "buttermilk",
            "थाली" to "meals", "मील्स" to "meals", "ಊಟ" to "meals", "ಮೀಲ್ಸ್" to "meals", "சாப்பாடு" to "meals", "மீல்ஸ்" to "meals",
            "बिरयानी" to "biryani", "ಬಿರಿಯಾನಿ" to "biryani", "பிரியாணி" to "biryani",
            "दूध" to "milk", "ಹಾಲು" to "milk", "பால்" to "milk",
            // Currency & Payment
            "रुपये" to "rupees", "रुपए" to "rupees", "रुपया" to "rupees", "रुपीस" to "rupees",
            "ರೂಪಾಯಿ" to "rupees", "ರುಪೀಸ್" to "rupees", "roopayi" to "rupees",
            "ரூபாய்" to "rupees", "ருபீஸ்" to "rupees", "ரூபா" to "rupees", "rooba" to "rupees",
            "எவ்வளவு" to "how much", "evlo" to "how much", "podu" to "add", "போடு" to "add",
            "नकद" to "cash", "कैश" to "cash", "काश्" to "cash", "कॅश" to "cash",
            "ಕ್ಯಾಶ್" to "cash", "ಕೇಶ್" to "cash", "ரொக்கம்" to "cash", "கேஷ்" to "cash", "காஷ்" to "cash",
            "उधार" to "udhari", "उधारी" to "udhari", "खाता" to "credit", "ಸಾಲ" to "udhari", "கடன்" to "credit", "கடனா" to "credit",
            "जीपे" to "gpay", "यूपीआई" to "upi", "यू पी आई" to "upi", "ಯುಪಿಐ" to "upi", "ಯು ಪಿ ಐ" to "upi",
            "ಜಿಪೇ" to "gpay", "யுபிஐ" to "upi", "யூபிஐ" to "upi", "யூ பி ஐ" to "upi", "ஜிபே" to "gpay", "ஜி பே" to "gpay",
            // Analytics / Queries / Actions (Hindi)
            "नमस्ते" to "hello", "हैलो" to "hello", "हेलो" to "hello",
            "धन्यवाद" to "thanks", "शुक्रिया" to "thanks",
            "आज" to "today", "कुल" to "total", "बिक्री" to "sales", "सेल" to "sales", "सेल्स" to "sales",
            "मुनाफा" to "profit", "लाभ" to "profit", "फायदा" to "profit",
            "स्टॉक" to "stock", "सबसे ज्यादा" to "most", "ज्यादा" to "more", "ज़्यादा" to "more",
            "जोड़ो" to "add", "डालो" to "add", "ऐड" to "add", "बंद करो" to "stop", "रोको" to "stop", "बस" to "stop",
            "हटाओ" to "remove", "निकालो" to "remove", "डिलीट" to "remove",
            "नया" to "new", "आइटम" to "item", "सामान" to "item", "प्रोडक्ट" to "product",
            "कीमत" to "price", "लागत" to "cost", "बिक्री मूल्य" to "sell",
            // Analytics / Queries / Actions (Tamil)
            "ஹலோ" to "hello", "வணக்கம்" to "hello", "நன்றி" to "thanks",
            "இன்னைக்கு" to "today", "இன்று" to "today", "innaiku" to "today", "inniku" to "today",
            "மொத்த" to "total", "மொத்தம்" to "total", "motham" to "total", "mottham" to "total",
            "விற்பனை" to "sales", "சேல்ஸ்" to "sales", "virpanai" to "sales",
            "லாபம்" to "profit", "laabam" to "profit",
            "ஸ்டாக்" to "stock", "இருப்பு" to "stock",
            "அதிகமா" to "most", "அதிகம்" to "most", "athigama" to "most", "athigam" to "most", "jasthi" to "most",
            "பண்ணிக்கோ" to "add", "பண்ணுங்க" to "add", "பண்ணு" to "add", "சேர்" to "add", "சேரு" to "add", "ஆட்" to "add",
            "paniko" to "add", "panniko" to "add", "pannu" to "add", "seru" to "add", "sethuko" to "add",
            "நீக்கு" to "remove", "neeku" to "remove", "eduthudu" to "remove",
            "புது" to "new", "பொருள்" to "product", "ஐட்டம்" to "item", "போதும்" to "stop", "நிறுத்து" to "stop", "pothum" to "stop",
            // Analytics / Queries / Actions (Kannada)
            "ನಮಸ್ಕಾರ" to "hello", "ಹಲೋ" to "hello", "ಧನ್ಯವಾದ" to "thanks",
            "இவತ್ತು" to "today", "ಇಂದು" to "today", "ಇಂದಿನ" to "today", "indina" to "today", "ivattu" to "today", "indu" to "today",
            "ಒಟ್ಟು" to "total", "ottu" to "total",
            "ಮಾರಾಟ" to "sales", "ಸೇಲ್ಸ್" to "sales", "maarata" to "sales",
            "ಲಾಭ" to "profit", "laabha" to "profit",
            "ಸ್ಟಾಕ್" to "stock", "ಹೆಚ್ಚು" to "most", "ಜಾಸ್ತಿ" to "most", "hechhu" to "most",
            "ಸೇರಿಸಿ" to "add", "ಹಾಕಿ" to "add", "ಆಡ್" to "add", "ಮಾಡು" to "add",
            "serisu" to "add", "haaki" to "add", "maadu" to "add",
            "ತೆಗೆದುಹಾಕಿ" to "remove", "ತೆಗಿ" to "remove", "tegi" to "remove",
            "ಹೊಸ" to "new", "ವಸ್ತು" to "product", "ಐಟಂ" to "item", "ಸಾಕು" to "stop", "ನಿಲ್ಲಿಸಿ" to "stop", "saaku" to "stop"
        )

        private val NON_CUSTOMER_WORDS = setOf(
            "hey", "hisab", "tea", "chai", "coffee", "bun", "dosa", "idli", "idly", "italy",
            "vada", "poori", "puri", "pongal", "upma", "bonda", "appam", "puttu", "parotta",
            "bajji", "samosa", "puff", "vadapav", "badam", "buttermilk", "moru", "chaas",
            "meals", "rice", "lemon", "tomato", "curd", "biryani", "milk", "filter",
            "powder", "packet", "packets", "took", "take", "give", "gave", "sold", "sell",
            "add", "added", "bought", "buy", "log", "logged", "record", "cash", "upi", "gpay",
            "phonepe", "paytm", "credit", "udhari", "khata", "rupee", "rupees", "rs", "for",
            "to", "from", "and", "with", "one", "two", "three", "four", "five", "six", "seven",
            "eight", "nine", "ten", "paid", "pay", "clear", "check", "show", "today", "total",
            "how", "much", "my", "profit", "sales", "stock", "bill", "last", "delete", "all",
            "data", "the", "a", "item", "items", "product", "remove", "hello", "hi", "more", "most"
        )

        // Common conversational/chatter words that must NEVER fuzzy-match menu items
        private val CATALOG_STOP_WORDS = setOf(
            "but", "see", "sea", "ten", "sun", "run", "fun", "gun", "son", "can", "fan", "man",
            "dad", "bad", "bug", "cut", "put", "got", "get", "lot", "bit", "ill", "dos", "yes",
            "yeah", "no", "not", "okay", "ok", "oh", "hmm", "well", "then", "now", "just",
            "like", "have", "has", "had", "was", "were", "are", "is", "be", "been", "will",
            "would", "could", "should", "did", "do", "does", "done", "this", "that", "these",
            "those", "there", "here", "what", "when", "where", "who", "why", "which", "how",
            "you", "your", "our", "they", "their", "she", "her", "him", "his", "its", "the",
            "good", "very", "thing", "fine", "nice", "great", "right", "sure", "say", "said",
            "tell", "told", "ask", "wait", "stop", "start", "come", "want", "need", "know", "think"
        )
    }

    var pendingDraft: PendingSaleDraft? = null
        private set

    var pendingPinAction: PinActionType? = null
        private set

    var pendingStockAdd: PendingStockAddition? = null
        private set

    fun hasPendingClarification(): Boolean = pendingDraft != null || pendingStockAdd != null

    fun clearPendingState() {
        pendingDraft = null
        pendingPinAction = null
        pendingStockAdd = null
    }

    fun verifyPinAndExecute(pin: String): PosTurnResult {
        val action = pendingPinAction ?: return PosTurnResult(
            handled = false,
            spokenReply = loc(
                en = "No pending action.",
                ta = "Pending action ethuvum illa.",
                hi = "कोई लंबित कार्य नहीं है।",
                kn = "ಯಾವುದೇ ಬಾಕಿ ಕ್ರಿಯೆ ಇಲ್ಲ."
            ),
            cardTitle = "Cancelled"
        )
        if (pin.trim() != ownerPin) {
            return PosTurnResult(
                handled = true,
                spokenReply = loc(
                    en = "Incorrect PIN. Action cancelled.",
                    ta = "Thappana PIN. Cancel panniachu.",
                    hi = "गलत पिन। कार्य रद्द कर दिया गया।",
                    kn = "ತಪ್ಪು ಪಿನ್. ಕ್ರಿಯೆ ರದ್ದುಗೊಳಿಸಲಾಗಿದೆ."
                ),
                cardTitle = "Wrong PIN",
                cardSubtitle = "No changes made",
                requiresPin = false
            ).also { pendingPinAction = null }
        }
        pendingPinAction = null
        return when (action) {
            PinActionType.DELETE_LAST_BILL -> {
                val deleted = store.deleteLastBill()
                if (deleted != null) {
                    PosTurnResult(
                        handled = true,
                        spokenReply = loc(
                            en = "Deleted last bill: ${deleted.summary}.",
                            ta = "Last bill ${deleted.summary} delete panniachu.",
                            hi = "आखिरी बिल ${deleted.summary} हटा दिया गया।",
                            kn = "ಕೊನೆಯ ಬಿಲ್ ${deleted.summary} ಅಳಿಸಲಾಗಿದೆ."
                        ),
                        cardTitle = "Bill Deleted",
                        cardSubtitle = "${deleted.summary} (₹${deleted.totalRupees})",
                        dbUpdated = true
                    )
                } else {
                    PosTurnResult(
                        handled = true,
                        spokenReply = loc(
                            en = "No bills found to delete.",
                            ta = "Delete panna bill ethuvum illa.",
                            hi = "हटाने के लिए कोई बिल नहीं मिला।",
                            kn = "ಅಳಿಸಲು ಯಾವುದೇ ಬಿಲ್ ಇಲ್ಲ."
                        ),
                        cardTitle = "Nothing to Delete"
                    )
                }
            }
            PinActionType.CLEAR_ALL_DATA -> {
                store.clearAllAndReseed()
                PosTurnResult(
                    handled = true,
                    spokenReply = loc(
                        en = "All data reset to initial catalog.",
                        ta = "Ella data reset panniachu.",
                        hi = "सभी डेटा प्रारंभिक सूची पर रीसेट हो गया।",
                        kn = "ಎಲ್ಲಾ ಡೇಟಾ ಆರಂಭಿಕ ಸ್ಥಿತಿಗೆ ಮರುಹೊಂದಿಸಲಾಗಿದೆ."
                    ),
                    cardTitle = "Data Reset",
                    cardSubtitle = "Catalog & seed ledger restored",
                    dbUpdated = true
                )
            }
        }
    }

    fun processUtterance(rawText: String): PosTurnResult {
        val cleaned = normalizeText(rawText)
        if (cleaned.isBlank()) {
            // Only explicit "Hello Hisab" triggers greeting in direct engine calls; bare "Hisab"/"Hey Hisab" never auto-speaks
            val trimmedRaw = rawText.trim().lowercase(Locale.ROOT)
            if (trimmedRaw.contains("hello") && (trimmedRaw.contains("hisab") || trimmedRaw.contains("hisaab"))) {
                return handleCasualConversation("hello")!!
            }
            return PosTurnResult(handled = false, spokenReply = "")
        }

        // Handle active multi-turn Stock Add Wizard BEFORE generic cancel/self-correction
        pendingStockAdd?.let { wizard ->
            return handleStockAddWizardTurn(wizard, cleaned, rawText)
        }

        // Pure cancel/undo phrase
        if (Regex("""^(?:cancel|stop|never\s*mind|nothing|forget\s*it|no\s*wait)$""").matches(cleaned)) {
            clearPendingState()
            return PosTurnResult(
                handled = true,
                spokenReply = loc(
                    en = "Cancelled.",
                    ta = "Cancel panniachu.",
                    hi = "रद्द कर दिया गया।",
                    kn = "ರದ್ದುಗೊಳಿಸಲಾಗಿದೆ."
                ),
                cardTitle = "Cancelled",
                cardSubtitle = "Pending command cleared"
            )
        }

        // Mid-sentence self-correction: "... no wait <new command>"
        val effective = applySelfCorrection(cleaned)
        if (effective.isBlank()) {
            clearPendingState()
            return PosTurnResult(
                handled = true,
                spokenReply = loc("Cancelled.", "Cancel panniachu.", "रद्द कर दिया गया।", "ರದ್ದುಗೊಳಿಸಲಾಗಿದೆ."),
                cardTitle = "Cancelled"
            )
        }

        // 1. Handle multi-turn sale payment clarification follow-up ("Cash", "UPI", "Ramesh credit")
        pendingDraft?.let { draft ->
            val clarified = handleClarificationAnswer(draft, effective)
            if (clarified != null) return clarified
        }

        // 2. PIN-guarded destructive commands
        if (containsAny(effective, "delete last bill", "remove last bill", "delete last transaction", "undo last bill", "undo last sale")) {
            pendingPinAction = PinActionType.DELETE_LAST_BILL
            return PosTurnResult(
                handled = true,
                spokenReply = loc(
                    en = "Enter your 4-digit owner PIN to delete the last bill.",
                    ta = "Last bill delete panna 4 digit PIN enter pannunga.",
                    hi = "आखिरी बिल हटाने के लिए 4 अंकों का ओनर पिन दर्ज करें।",
                    kn = "ಕೊನೆಯ ಬಿಲ್ ಅಳಿಸಲು 4 ಅಂಕಿಯ ಪಿನ್ ನಮೂದಿಸಿ."
                ),
                cardTitle = "Owner PIN Required",
                cardSubtitle = "Confirm delete last bill",
                requiresPin = true
            )
        }
        if (containsAny(effective, "clear all data", "reset all data", "delete all data", "wipe all data")) {
            pendingPinAction = PinActionType.CLEAR_ALL_DATA
            return PosTurnResult(
                handled = true,
                spokenReply = loc(
                    en = "Enter your 4-digit owner PIN to clear all data.",
                    ta = "Ella data clear panna 4 digit PIN enter pannunga.",
                    hi = "सभी डेटा साफ करने के लिए 4 अंकों का ओनर पिन दर्ज करें।",
                    kn = "ಎಲ್ಲಾ ಡೇಟಾ ತೆರವುಗೊಳಿಸಲು 4 ಅಂಕಿಯ ಪಿನ್ ನಮೂದಿಸಿ."
                ),
                cardTitle = "Owner PIN Required",
                cardSubtitle = "Confirm clear all data",
                requiresPin = true
            )
        }

        // 3. Casual Conversation ("Hello Hisab", "How are you", "Thanks", etc.)
        handleCasualConversation(effective)?.let { return it }

        // 4. Top-selling product query ("Which product has more sales?")
        if (isTopSellingQuery(effective)) {
            return handleTopSellingQuery()
        }

        // 5. Analytics & casual business questions
        if (isRevenueOrProfitQuery(effective)) {
            val m = store.getTodayMetrics()
            val reply = when (responseLanguage) {
                "ta" -> "Innaiku total sales ${m.todayRevenue} rooba, profit ${m.todayProfit} rooba."
                "hi" -> "आज की कुल बिक्री ${m.todayRevenue} रुपये और मुनाफा ${m.todayProfit} रुपये है."
                "kn" -> "ಇಂದಿನ ಒಟ್ಟು ಮಾರಾಟ ${m.todayRevenue} ರೂಪಾಯಿ, ಲಾಭ ${m.todayProfit} ರೂಪಾಯಿ."
                else -> if (effective.contains("profit") && !effective.contains("make") && !effective.contains("sales")) {
                    "Today's net profit is ${m.todayProfit} rupees from ${m.todayRevenue} rupees in sales."
                } else {
                    "Today you made ${m.todayRevenue} rupees with ${m.todayProfit} rupees profit."
                }
            }
            return PosTurnResult(
                handled = true,
                spokenReply = reply,
                cardTitle = "Today: ₹${m.todayRevenue} • Profit ₹${m.todayProfit}",
                cardSubtitle = "Cash ₹${m.cashTotal} • UPI ₹${m.upiTotal} • Credit ₹${m.pendingCreditTotal}"
            )
        }

        if (isStockQuery(effective)) {
            return handleStockQuery(effective)
        }

        if (isCreditInquiry(effective)) {
            return handleCreditInquiry(effective)
        }

        // 6. Remove product from stock ("Remove bun", "Remove product tea")
        tryParseRemoveProduct(effective)?.let { return it }

        // 7. Interactive / direct new stock product addition ("Add items in stock", "Add product")
        tryStartOrExecuteStockAddition(effective)?.let { return it }

        // 8. Customer credit settlement ("Ramesh paid 50", "Clear Ramesh credit")
        tryParseCreditSettlement(effective)?.let { return it }

        // 9. Restocking existing catalog item ("Added 50 tea packets", "Bought 20 buns")
        tryParseRestock(effective)?.let { return it }

        // 10. Sales & Billing ("2 coffee cash", "Ramesh took two tea and one bun", "dosa 50 rupees add")
        tryParseSale(effective)?.let { return it }

        // Do NOT speak "Repeat again" — stay silent and wait cleanly
        return PosTurnResult(
            handled = false,
            spokenReply = "",
            cardTitle = "Listening...",
            cardSubtitle = "",
            isUnrecognized = true
        )
    }

    fun normalizeText(raw: String): String {
        var s = raw.trim()
        val sb = StringBuilder(s.length)
        for (ch in s) {
            sb.append(SCRIPT_DIGIT_MAP[ch] ?: ch)
        }
        s = sb.toString()

        for ((src, dst) in SCRIPT_TERM_REPLACEMENTS) {
            s = s.replace(src, " $dst ")
        }

        s = s.lowercase(Locale.ROOT)
            .replace("₹", " rupees ")
            .replace(Regex("""^(?:hey\s+hisab|hi\s+hisab|hello\s+hisab|hisab)[\s,.:;!?-]*"""), "")
            .replace(Regex("""[^\p{L}\p{M}\p{N}\s.]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

        val tokens = s.split(" ").filter { it.isNotBlank() }
        val outTokens = ArrayList<String>(tokens.size)
        var i = 0
        while (i < tokens.size) {
            val tok = tokens[i]
            val num = MULTILINGUAL_NUMBER_WORDS[tok]
            if (num != null) {
                val nextNum = if (i + 1 < tokens.size) MULTILINGUAL_NUMBER_WORDS[tokens[i + 1]] else null
                if (num in listOf(20, 30, 40, 50, 60, 70, 80, 90) && nextNum != null && nextNum in 1..9) {
                    outTokens.add((num + nextNum).toString())
                    i += 2
                    continue
                }
                if (num in 1..9 && tokens.getOrNull(i + 1) in setOf("hundred", "sau", "nooru")) {
                    val unitAfter = tokens.getOrNull(i + 2)?.let { MULTILINGUAL_NUMBER_WORDS[it] }
                    if (unitAfter != null && unitAfter < 100) {
                        outTokens.add((num * 100 + unitAfter).toString())
                        i += 3
                        continue
                    }
                    outTokens.add((num * 100).toString())
                    i += 2
                    continue
                }
                outTokens.add(num.toString())
            } else {
                outTokens.add(tok)
            }
            i++
        }
        return outTokens.joinToString(" ")
    }

    private fun applySelfCorrection(text: String): String {
        val markers = listOf("no wait", "sorry wait", "wait actually", "actually", "sorry")
        var result = text
        for (marker in markers) {
            val idx = result.lastIndexOf(marker)
            if (idx >= 0) {
                val after = result.substring(idx + marker.length).trim()
                if (after.isNotBlank()) {
                    result = after
                }
            }
        }
        return result.trim()
    }

    private fun handleCasualConversation(s: String): PosTurnResult? {
        if (Regex("""^(?:hello|hi|hey|good morning|good evening|good afternoon)$""").matches(s) ||
            (containsAny(s, "hello", "good morning", "good evening") && s.split(" ").size <= 3)
        ) {
            return PosTurnResult(
                handled = true,
                spokenReply = loc(
                    en = "Hello! I am NammaHisab, ready to help with your shop sales and stock.",
                    ta = "Vanakkam! Naan NammaHisab, unga kadai billing and stock help panna ready.",
                    hi = "नमस्ते! मैं नम्माहिसाब हूँ। आपकी दुकान की बिक्री और स्टॉक में मदद के लिए तैयार हूँ।",
                    kn = "ನಮಸ್ಕಾರ! ನಾನು ನಮ್ಮಹಿಸಾಬ್. ನಿಮ್ಮ ಅಂಗಡಿಯ ಮಾರಾಟ ಮತ್ತು ಸ್ಟಾಕ್ ಸಹಾಯಕ್ಕೆ ಸಿದ್ಧವಾಗಿದ್ದೇನೆ."
                ),
                cardTitle = "NammaHisab",
                cardSubtitle = "Ready for billing & stock"
            )
        }
        if (containsAny(s, "how are you", "epdi irukka", "epdi irukinga", "kaise ho", "hegiddira")) {
            return PosTurnResult(
                handled = true,
                spokenReply = loc(
                    en = "I am doing great! Ready whenever you want to log a sale or check your numbers.",
                    ta = "Naan nalla iruken! Billing podava illa sales paakkanuma?",
                    hi = "मैं बिल्कुल ठीक हूँ! जब चाहें बिक्री दर्ज करें या हिसाब पूछें।",
                    kn = "ನಾನು ಚೆನ್ನಾಗಿದ್ದೇನೆ! ಮಾರಾಟ ದಾಖಲಿಸಲು ಅಥವಾ ಲೆಕ್ಕ ನೋಡಲು ಹೇಳಿ."
                ),
                cardTitle = "Doing Great!",
                cardSubtitle = "Ready to assist"
            )
        }
        if (containsAny(s, "thanks", "thank you", "nandri", "dhanyawad", "dhanyavaad")) {
            return PosTurnResult(
                handled = true,
                spokenReply = loc(
                    en = "You're welcome! Let me know if you need anything else.",
                    ta = "Nandri! Vera ethavathu venumna sollunga.",
                    hi = "आपका स्वागत है! और कुछ मदद चाहिए तो बताइए।",
                    kn = "ಧನ್ಯವಾದಗಳು! ಇನ್ನೇನಾದರೂ ಸಹಾಯ ಬೇಕಿದ್ದರೆ ಹೇಳಿ."
                ),
                cardTitle = "You're Welcome"
            )
        }
        return null
    }

    private fun isTopSellingQuery(s: String): Boolean {
        val hasSuperlative = containsAny(s, "most", "more sales", "top", "best", "highest", "popular", "maximum")
        val hasSalesOrItem = containsAny(s, "product", "item", "sales", "sold", "selling")
        return hasSuperlative && hasSalesOrItem && !containsAny(s, "add", "remove", "delete")
    }

    private fun handleTopSellingQuery(): PosTurnResult {
        val txs = store.getTransactions().filter { it.paymentMode in setOf("CASH", "UPI", "CREDIT") }
        if (txs.isEmpty()) {
            return PosTurnResult(
                handled = true,
                spokenReply = loc(
                    en = "No sales recorded yet today.",
                    ta = "Innaiku innu sales ethuvum add aagala.",
                    hi = "आज अभी तक कोई बिक्री दर्ज नहीं हुई है।",
                    kn = "ಇಂದು ಇನ್ನೂ ಯಾವುದೇ ಮಾರಾಟ ದಾಖಲಾಗಿಲ್ಲ."
                ),
                cardTitle = "No Sales Yet"
            )
        }
        val countsByItem = LinkedHashMap<String, Int>()
        val linePattern = Regex("""(\d+)\s*x\s*([^,]+)""", RegexOption.IGNORE_CASE)
        for (tx in txs) {
            for (m in linePattern.findAll(tx.itemsDesc)) {
                val qty = m.groupValues[1].toIntOrNull() ?: 0
                val name = m.groupValues[2].trim()
                if (qty > 0 && name.isNotBlank()) {
                    countsByItem[name] = (countsByItem[name] ?: 0) + qty
                }
            }
        }
        if (countsByItem.isEmpty()) {
            return PosTurnResult(
                handled = true,
                spokenReply = loc(
                    en = "No item-wise sales breakdown is available yet.",
                    ta = "Item wise sales details innu illa.",
                    hi = "अभी तक आइटम के अनुसार बिक्री का विवरण उपलब्ध नहीं है।",
                    kn = "ಐಟಂ ಪ್ರಕಾರ ಮಾರಾಟದ ವಿವರ ಇನ್ನೂ ಲಭ್ಯವಿಲ್ಲ."
                ),
                cardTitle = "Top Selling Item"
            )
        }
        val sorted = countsByItem.entries.sortedByDescending { it.value }
        val top = sorted.first()
        val runnerUp = sorted.getOrNull(1)
        val reply = if (runnerUp != null) {
            loc(
                en = "${top.key} has the most sales with ${top.value} units sold, followed by ${runnerUp.key} with ${runnerUp.value}.",
                ta = "${top.key} thaan athigama ${top.value} sale aayiruku. Aduthu ${runnerUp.key} ${runnerUp.value}.",
                hi = "${top.key} की सबसे ज्यादा ${top.value} बिक्री हुई है, और उसके बाद ${runnerUp.key} की ${runnerUp.value} बिक्री हुई है।",
                kn = "${top.key} ಅತಿ ಹೆಚ್ಚು ${top.value} ಮಾರಾಟವಾಗಿದೆ, ನಂತರ ${runnerUp.key} ${runnerUp.value} ಮಾರಾಟವಾಗಿದೆ."
            )
        } else {
            loc(
                en = "${top.key} has the most sales with ${top.value} units sold.",
                ta = "${top.key} thaan athigama ${top.value} sale aayiruku.",
                hi = "${top.key} की सबसे ज्यादा ${top.value} बिक्री हुई है।",
                kn = "${top.key} ಅತಿ ಹೆಚ್ಚು ${top.value} ಮಾರಾಟವಾಗಿದೆ."
            )
        }
        return PosTurnResult(
            handled = true,
            spokenReply = reply,
            cardTitle = "Top Item: ${top.key} (${top.value})",
            cardSubtitle = sorted.take(3).joinToString(" • ") { "${it.key}: ${it.value}" }
        )
    }

    private fun tryParseRemoveProduct(s: String): PosTurnResult? {
        if (!containsAny(s, "remove", "delete")) return null
        if (containsAny(s, "last bill", "last transaction", "all data", "bill")) return null

        val inventory = store.getInventory()
        val target = findBestCatalogItem(s, inventory) ?: return PosTurnResult(
            handled = true,
            spokenReply = loc(
                en = "Which product do you want to remove? Please say the product name.",
                ta = "Entha item remove pannanum? Item name sollunga.",
                hi = "आप कौन सा प्रोडक्ट हटाना चाहते हैं? प्रोडक्ट का नाम बताइए।",
                kn = "ಯಾವ ವಸ್ತುವನ್ನು ತೆಗೆದುಹಾಕಬೇಕು? ದಯವಿಟ್ಟು ಹೆಸರನ್ನು ಹೇಳಿ."
            ),
            cardTitle = "Product Not Found"
        )
        val removed = store.removeInventoryItem(target.id) ?: return null
        return PosTurnResult(
            handled = true,
            spokenReply = loc(
                en = "Removed ${removed.name} from your stock catalog.",
                ta = "${removed.name} stock la irunthu remove panniachu.",
                hi = "${removed.name} को स्टॉक सूची से हटा दिया गया है।",
                kn = "${removed.name} ಅನ್ನು ಸ್ಟಾಕ್ ಪಟ್ಟಿಯಿಂದ ತೆಗೆದುಹಾಕಲಾಗಿದೆ."
            ),
            cardTitle = "Removed ${removed.name}",
            cardSubtitle = "Deleted from Stock",
            dbUpdated = true
        )
    }

    private fun tryStartOrExecuteStockAddition(s: String): PosTurnResult? {
        val wantsNewStockItem =
            (containsAny(s, "add", "new") && containsAny(s, "stock", "product", "products", "item", "items", "catalog")) ||
                containsAny(s, "add item", "add items", "add product", "new product", "new item")
        if (!wantsNewStockItem) return null

        // If owner spoke everything in one shot e.g. "add product dosa cost 30 sell 50 stock 20"
        val costMatch = Regex("""cost(?:\s*price)?\s*(\d+)""").find(s)?.groupValues?.get(1)?.toIntOrNull()
        val sellMatch = Regex("""(?:sell|selling|sale)(?:\s*price)?\s*(\d+)""").find(s)?.groupValues?.get(1)?.toIntOrNull()
        val stockMatch = Regex("""(?:stock|qty|quantity)\s*(\d+)""").find(s)?.groupValues?.get(1)?.toIntOrNull()
        if (costMatch != null && sellMatch != null) {
            val rawCandidate = s
                .replace(Regex("""\b(?:add|new|these|the|in|to|into|product|products|item|items|stock|catalog|cost|price|sell|selling|sale|qty|quantity|\d+)\b"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
            val extractedName = MenuVocabulary.canonicalizeItemName(rawCandidate)
            if (extractedName.isNotBlank()) {
                val qty = stockMatch ?: 10
                val saved = store.addOrUpdateStockItem(
                    name = extractedName,
                    costPriceRupees = costMatch,
                    sellPriceRupees = sellMatch,
                    stockQty = qty,
                    aliases = MenuVocabulary.aliasesForItem(extractedName)
                )
                return PosTurnResult(
                    handled = true,
                    spokenReply = loc(
                        en = "${saved.name} added to stock. Cost ${saved.costPriceRupees}, sell ${saved.sellPriceRupees}, quantity ${saved.stockQty}.",
                        ta = "${saved.name} stock la add panniachu. Cost ${saved.costPriceRupees}, sell ${saved.sellPriceRupees}, qty ${saved.stockQty}.",
                        hi = "${saved.name} स्टॉक में जुड़ गया। लागत ${saved.costPriceRupees}, बिक्री ${saved.sellPriceRupees}, मात्रा ${saved.stockQty}।",
                        kn = "${saved.name} ಸ್ಟಾಕ್‌ಗೆ ಸೇರಿಸಲಾಗಿದೆ. ವೆಚ್ಚ ${saved.costPriceRupees}, ಮಾರಾಟ ಬೆಲೆ ${saved.sellPriceRupees}, ಪ್ರಮಾಣ ${saved.stockQty}."
                    ),
                    cardTitle = "Added ${saved.name}",
                    cardSubtitle = "Cost ₹${saved.costPriceRupees} • Sell ₹${saved.sellPriceRupees} • Qty ${saved.stockQty}",
                    dbUpdated = true
                )
            }
        }

        // If trigger sentence already named a dish (e.g. "add item idli" / "add product dosa"), jump straight to Cost Price!
        val inlineCandidate = s
            .replace(Regex("""\b(?:add|new|these|the|in|to|into|product|products|item|items|stock|catalog)\b"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        val inlinePreset = MenuVocabulary.findPreset(inlineCandidate)
        if (inlinePreset != null) {
            pendingStockAdd = PendingStockAddition(
                step = StockAddStep.COST_PRICE,
                itemName = inlinePreset.canonicalName,
                addedCount = 0
            )
            return PosTurnResult(
                handled = true,
                spokenReply = loc(
                    en = "What is the cost price for ${inlinePreset.canonicalName}?",
                    ta = "${inlinePreset.canonicalName} cost price evlo rooba?",
                    hi = "${inlinePreset.canonicalName} की खरीद कीमत कितने रुपये है?",
                    kn = "${inlinePreset.canonicalName} ಕೊಳ್ಳುವ ಬೆಲೆ ಎಷ್ಟು ರೂಪಾಯಿ?"
                ),
                cardTitle = "Add ${inlinePreset.canonicalName} (2/4)",
                cardSubtitle = "Waiting for cost price...",
                awaitingClarification = true
            )
        }

        // Start continuous interactive Stock Addition session
        pendingStockAdd = PendingStockAddition(step = StockAddStep.NAME, addedCount = 0)
        return PosTurnResult(
            handled = true,
            spokenReply = loc(
                en = "Sure, let's add items to stock. What is the item name?",
                ta = "Sari, stock la item add pannalam. Item name sollunga?",
                hi = "ज़रूर, स्टॉक में आइटम जोड़ते हैं। आइटम का नाम क्या है?",
                kn = "ಸರಿ, ಸ್ಟಾಕ್‌ಗೆ ವಸ್ತು ಸೇರಿಸೋಣ. ವಸ್ತುವಿನ ಹೆಸರು ಏನು?"
            ),
            cardTitle = "Add Stock Item (1/4)",
            cardSubtitle = "Say the item name (or say stop)",
            awaitingClarification = true
        )
    }

    private fun handleStockAddWizardTurn(
        wizard: PendingStockAddition,
        cleaned: String,
        rawText: String
    ): PosTurnResult {
        if (containsAny(cleaned, "stop", "done", "finish", "finished", "cancel", "no more", "thats all", "that is all", "end", "exit", "no")) {
            val count = wizard.addedCount
            pendingStockAdd = null
            return if (count > 0) {
                PosTurnResult(
                    handled = true,
                    spokenReply = loc(
                        en = "Done. Added $count items to stock.",
                        ta = "Mudinjidhu. $count items stock la added.",
                        hi = "हो गया। स्टॉक में $count आइटम जोड़ दिए गए।",
                        kn = "ಮುಗಿಯಿತು. ಸ್ಟಾಕ್‌ಗೆ $count ವಸ್ತುಗಳನ್ನು ಸೇರಿಸಲಾಗಿದೆ."
                    ),
                    cardTitle = "Stock Updated ($count added)",
                    cardSubtitle = "Interactive session finished"
                )
            } else {
                PosTurnResult(
                    handled = true,
                    spokenReply = loc("Cancelled.", "Cancel panniachu.", "रद्द कर दिया गया।", "ರದ್ದುಗೊಳಿಸಲಾಗಿದೆ."),
                    cardTitle = "Cancelled"
                )
            }
        }

        val firstNum = Regex("""\b(\d+)\b""").find(cleaned)?.groupValues?.get(1)?.toIntOrNull()

        return when (wizard.step) {
            StockAddStep.NAME -> {
                val rawCandidate = cleaned
                    .replace(Regex("""\b(?:item|product|name|is|the|called|add|please|1|oru|ek|ondu)\b"""), " ")
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                    .ifBlank { rawText.trim() }
                val candidateName = MenuVocabulary.canonicalizeItemName(rawCandidate)

                if (candidateName.isBlank()) {
                    return PosTurnResult(
                        handled = true,
                        spokenReply = loc(
                            en = "Please say the item name, or say stop.",
                            ta = "Item name sollunga, illa stop sollunga.",
                            hi = "कृपया आइटम का नाम बताइए, या रुकने के लिए बस बोलिए।",
                            kn = "ದಯವಿಟ್ಟು ವಸ್ತುವಿನ ಹೆಸರು ಹೇಳಿ, ಅಥವಾ ಸಾಕು ಎಂದು ಹೇಳಿ."
                        ),
                        cardTitle = "Add Stock Item (1/4)",
                        cardSubtitle = "Waiting for item name...",
                        awaitingClarification = true
                    )
                }
                pendingStockAdd = wizard.copy(step = StockAddStep.COST_PRICE, itemName = candidateName)
                PosTurnResult(
                    handled = true,
                    spokenReply = loc(
                        en = "What is the cost price for $candidateName?",
                        ta = "$candidateName cost price evlo rooba?",
                        hi = "$candidateName की खरीद कीमत कितने रुपये है?",
                        kn = "$candidateName ಕೊಳ್ಳುವ ಬೆಲೆ ಎಷ್ಟು ರೂಪಾಯಿ?"
                    ),
                    cardTitle = "Add $candidateName (2/4)",
                    cardSubtitle = "Waiting for cost price...",
                    awaitingClarification = true
                )
            }
            StockAddStep.COST_PRICE -> {
                if (firstNum == null || firstNum <= 0) {
                    return PosTurnResult(
                        handled = true,
                        spokenReply = loc(
                            en = "Please say the cost price in rupees for ${wizard.itemName}.",
                            ta = "${wizard.itemName} cost price number la sollunga.",
                            hi = "कृपया ${wizard.itemName} की खरीद कीमत रुपये में बताइए।",
                            kn = "ದಯವಿಟ್ಟು ${wizard.itemName} ಕೊಳ್ಳುವ ಬೆಲೆಯನ್ನು ರೂಪಾಯಿಗಳಲ್ಲಿ ಹೇಳಿ."
                        ),
                        cardTitle = "Add ${wizard.itemName} (2/4)",
                        cardSubtitle = "Waiting for cost price...",
                        awaitingClarification = true
                    )
                }
                pendingStockAdd = wizard.copy(step = StockAddStep.SELL_PRICE, costPriceRupees = firstNum)
                PosTurnResult(
                    handled = true,
                    spokenReply = loc(
                        en = "Got it, cost ₹$firstNum. What is the selling price for ${wizard.itemName}?",
                        ta = "Sari, cost $firstNum rooba. Sell price evlo rooba?",
                        hi = "ठीक है, लागत $firstNum रुपये। बिक्री कीमत क्या है?",
                        kn = "ಸರಿ, ವೆಚ್ಚ $firstNum ರೂಪಾಯಿ. ಮಾರಾಟ ಬೆಲೆ ಎಷ್ಟು?"
                    ),
                    cardTitle = "Add ${wizard.itemName} (3/4)",
                    cardSubtitle = "Cost ₹$firstNum • Waiting for sell price...",
                    awaitingClarification = true
                )
            }
            StockAddStep.SELL_PRICE -> {
                if (firstNum == null || firstNum <= 0) {
                    return PosTurnResult(
                        handled = true,
                        spokenReply = loc(
                            en = "Please say the selling price in rupees for ${wizard.itemName}.",
                            ta = "${wizard.itemName} sell price number la sollunga.",
                            hi = "कृपया ${wizard.itemName} की बिक्री कीमत रुपये में बताइए।",
                            kn = "ದಯವಿಟ್ಟು ${wizard.itemName} ಮಾರಾಟ ಬೆಲೆಯನ್ನು ಹೇಳಿ."
                        ),
                        cardTitle = "Add ${wizard.itemName} (3/4)",
                        cardSubtitle = "Waiting for selling price...",
                        awaitingClarification = true
                    )
                }
                pendingStockAdd = wizard.copy(step = StockAddStep.STOCK_QTY, sellPriceRupees = firstNum)
                PosTurnResult(
                    handled = true,
                    spokenReply = loc(
                        en = "Selling price ₹$firstNum. How many units in stock?",
                        ta = "Sell price $firstNum rooba. Stock la ethana iruku?",
                        hi = "बिक्री कीमत $firstNum रुपये। स्टॉक में कितनी मात्रा है?",
                        kn = "ಮಾರಾಟ ಬೆಲೆ $firstNum ರೂಪಾಯಿ. ಸ್ಟಾಕ್‌ನಲ್ಲಿ ಎಷ್ಟು ಇವೆ?"
                    ),
                    cardTitle = "Add ${wizard.itemName} (4/4)",
                    cardSubtitle = "Cost ₹${wizard.costPriceRupees} • Sell ₹$firstNum • Waiting qty...",
                    awaitingClarification = true
                )
            }
            StockAddStep.STOCK_QTY -> {
                val qty = firstNum ?: 10
                val saved = store.addOrUpdateStockItem(
                    name = wizard.itemName,
                    costPriceRupees = wizard.costPriceRupees,
                    sellPriceRupees = wizard.sellPriceRupees,
                    stockQty = qty,
                    aliases = MenuVocabulary.aliasesForItem(wizard.itemName)
                )
                val nextCount = wizard.addedCount + 1
                // Stay in interactive loop so user can keep adding items until they say stop!
                pendingStockAdd = PendingStockAddition(step = StockAddStep.NAME, addedCount = nextCount)
                PosTurnResult(
                    handled = true,
                    spokenReply = loc(
                        en = "${saved.name} added! Say the next item name, or say stop when done.",
                        ta = "${saved.name} added! Adutha item name sollunga, illa stop sollunga.",
                        hi = "${saved.name} जोड़ दिया गया! अगला आइटम बताएं, या रुकने के लिए बस बोलें।",
                        kn = "${saved.name} ಸೇರಿಸಲಾಗಿದೆ! ಮುಂದಿನ ವಸ್ತುವಿನ ಹೆಸರು ಹೇಳಿ, ಅಥವಾ ಸಾಕು ಎಂದು ಹೇಳಿ."
                    ),
                    cardTitle = "Added ${saved.name} (Qty $qty)",
                    cardSubtitle = "Say next item name or say stop",
                    awaitingClarification = true,
                    dbUpdated = true
                )
            }
        }
    }

    private fun handleClarificationAnswer(draft: PendingSaleDraft, answer: String): PosTurnResult? {
        val mode = detectPaymentMode(answer) ?: when {
            containsAny(answer, "kash", "kesh", "case", "cast", "gas") -> "CASH"
            containsAny(answer, "upi", "up i", "u p", "you pi", "g pay", "yupi", "upai", "pay") -> "UPI"
            else -> return null
        }
        val updatedCustomer = if (mode == "CREDIT" && draft.customerName.isBlank()) {
            extractCustomerName(answer, store.getInventory(), store.getCredits()) ?: "Walk-in Customer"
        } else {
            draft.customerName
        }
        val finalSummary = if (updatedCustomer.isNotBlank() && !draft.summary.contains(updatedCustomer, ignoreCase = true)) {
            "${draft.summary} • $updatedCustomer"
        } else {
            draft.summary
        }
        val finalizedDraft = draft.copy(customerName = updatedCustomer, summary = finalSummary)
        pendingDraft = null
        val tx = store.recordSale(finalizedDraft, mode)
        val label = mode.lowercase(Locale.ROOT)
        val reply = formatSaleAddedReply(tx, label)
        return PosTurnResult(
            handled = true,
            spokenReply = reply,
            cardTitle = "₹${tx.totalRupees} $mode Added",
            cardSubtitle = "${tx.summary} • Profit ₹${tx.profitRupees}",
            dbUpdated = true
        )
    }

    private fun formatSaleAddedReply(tx: TransactionEntity, modeLabel: String): String {
        return when (responseLanguage) {
            "ta" -> "${tx.summary} $modeLabel, ${tx.totalRupees} rooba added."
            "hi" -> "${tx.summary} $modeLabel, ${tx.totalRupees} रुपये जोड़ दिया गया."
            "kn" -> "${tx.summary} $modeLabel, ${tx.totalRupees} ರೂಪಾಯಿ ಸೇರಿಸಲಾಗಿದೆ."
            else -> "${tx.summary} $modeLabel, ${tx.totalRupees} rupees added."
        }
    }

    private fun isRevenueOrProfitQuery(s: String): Boolean {
        if (s.contains("owe")) return false
        val hasQuestionIntent = containsAny(
            s,
            "how much", "what is my", "whats my", "today total", "todays total",
            "did i make", "made today", "profit", "revenue", "sales", "earned", "income", "summary"
        )
        return hasQuestionIntent && !containsAny(s, "sold", "give", "took", "added", "bought", "paid", "log", "more sales", "most")
    }

    private fun isStockQuery(s: String): Boolean {
        return containsAny(s, "stock", "running low", "low stock", "inventory", "how many left") &&
            !containsAny(s, "restock", "added", "add", "bought", "new")
    }

    private fun handleStockQuery(s: String): PosTurnResult {
        val inventory = store.getInventory()
        val matchedItem = findBestCatalogItem(s, inventory)
        if (matchedItem != null && !s.contains("low")) {
            val reply = when (responseLanguage) {
                "ta" -> "${matchedItem.name} ${matchedItem.stockQty} stock iruku."
                "hi" -> "${matchedItem.name} का स्टॉक ${matchedItem.stockQty} बचा है."
                "kn" -> "${matchedItem.name} ${matchedItem.stockQty} ಸ್ಟಾಕ್ ಇದೆ."
                else -> {
                    val status = if (matchedItem.stockQty <= matchedItem.minStockThreshold) "Low stock!" else "In stock."
                    "${matchedItem.name} has ${matchedItem.stockQty} left. $status"
                }
            }
            return PosTurnResult(
                handled = true,
                spokenReply = reply,
                cardTitle = "${matchedItem.name}: ${matchedItem.stockQty} left",
                cardSubtitle = "Sell ₹${matchedItem.sellPriceRupees} • Min ${matchedItem.minStockThreshold}"
            )
        }
        val lowItems = inventory.filter { it.stockQty <= it.minStockThreshold }
        if (lowItems.isEmpty()) {
            return PosTurnResult(
                handled = true,
                spokenReply = loc(
                    en = "All items are well stocked.",
                    ta = "Ella items um full stock la iruku.",
                    hi = "सभी आइटम पर्याप्त स्टॉक में हैं।",
                    kn = "ಎಲ್ಲಾ ವಸ್ತುಗಳು ಸಾಕಷ್ಟು ಸ್ಟಾಕ್‌ನಲ್ಲಿವೆ."
                ),
                cardTitle = "Stock Healthy",
                cardSubtitle = inventory.joinToString(", ") { "${it.name}: ${it.stockQty}" }
            )
        }
        val lowDesc = lowItems.joinToString(", ") { "${it.name} (${it.stockQty} left)" }
        return PosTurnResult(
            handled = true,
            spokenReply = loc(
                en = "Running low: ${lowItems.joinToString(", ") { "${it.name} with ${it.stockQty} left" }}.",
                ta = "Stock kammiya iruku: ${lowItems.joinToString(", ") { "${it.name} ${it.stockQty}" }}.",
                hi = "कम स्टॉक: ${lowItems.joinToString(", ") { "${it.name} ${it.stockQty}" }}।",
                kn = "ಕಡಿಮೆ ಸ್ಟಾಕ್: ${lowItems.joinToString(", ") { "${it.name} ${it.stockQty}" }}."
            ),
            cardTitle = "Low Stock Alert (${lowItems.size})",
            cardSubtitle = lowDesc
        )
    }

    private fun isCreditInquiry(s: String): Boolean {
        return containsAny(s, "owe", "owes", "credit balance", "how much balance", "khata balance")
    }

    private fun handleCreditInquiry(s: String): PosTurnResult {
        val credits = store.getCredits().filter { it.balanceRupees > 0 }
        val mentioned = credits.firstOrNull { s.contains(it.displayName.lowercase(Locale.ROOT)) }
        if (mentioned != null) {
            return PosTurnResult(
                handled = true,
                spokenReply = loc(
                    en = "${mentioned.displayName} owes ${mentioned.balanceRupees} rupees.",
                    ta = "${mentioned.displayName} ${mentioned.balanceRupees} rooba kadan tharanum.",
                    hi = "${mentioned.displayName} पर ${mentioned.balanceRupees} रुपये उधार बाकी है।",
                    kn = "${mentioned.displayName} ${mentioned.balanceRupees} ರೂಪಾಯಿ ಸಾಲ ಕೊಡಬೇಕಿದೆ."
                ),
                cardTitle = "${mentioned.displayName} Credit: ₹${mentioned.balanceRupees}",
                cardSubtitle = "Pending khata balance"
            )
        }
        val total = credits.sumOf { it.balanceRupees }
        return PosTurnResult(
            handled = true,
            spokenReply = loc(
                en = "Total pending customer credit is $total rupees.",
                ta = "Moththa customer kadan $total rooba.",
                hi = "कुल बाकी उधार $total रुपये है।",
                kn = "ಒಟ್ಟು ಬಾಕಿ ಸಾಲ $total ರೂಪಾಯಿ."
            ),
            cardTitle = "Total Credit: ₹$total",
            cardSubtitle = credits.joinToString(", ") { "${it.displayName} ₹${it.balanceRupees}" }.ifBlank { "No pending credit" }
        )
    }

    private fun tryParseCreditSettlement(s: String): PosTurnResult? {
        val hasSettleVerb = containsAny(s, "paid", "settled", "cleared", "clear", "gave")
        val mentionsCreditWord = containsAny(s, "credit", "udhari", "khata")
        if (!hasSettleVerb && !mentionsCreditWord) return null
        if (containsAny(s, "took", "sold", "give", "tea", "bun", "coffee", "packet")) return null

        val credits = store.getCredits()
        val matchedCustomer = credits.firstOrNull { s.contains(it.displayName.lowercase(Locale.ROOT)) }
            ?: return null

        val amount = Regex("""\b(\d+)\b""").find(s)?.groupValues?.get(1)?.toIntOrNull()
        val updated = store.settleCredit(matchedCustomer.displayName, amount) ?: return PosTurnResult(
            handled = true,
            spokenReply = "${matchedCustomer.displayName} has no pending credit.",
            cardTitle = "${matchedCustomer.displayName}: ₹0"
        )
        val paidNow = matchedCustomer.balanceRupees - updated.balanceRupees
        val reply = if (updated.balanceRupees == 0) {
            loc(
                en = "Cleared ${updated.displayName} credit of $paidNow rupees.",
                ta = "${updated.displayName} kadan $paidNow rooba clear panniachu.",
                hi = "${updated.displayName} का $paidNow रुपये उधार चुकता हो गया।",
                kn = "${updated.displayName} ಅವರ $paidNow ರೂಪಾಯಿ ಸಾಲ ತೀರಿದೆ."
            )
        } else {
            loc(
                en = "Recorded $paidNow rupees from ${updated.displayName}. Remaining credit is ${updated.balanceRupees} rupees.",
                ta = "${updated.displayName} $paidNow rooba koduthanga. Balance kadan ${updated.balanceRupees} rooba.",
                hi = "${updated.displayName} ने $paidNow रुपये दिए। बाकी उधार ${updated.balanceRupees} रुपये है।",
                kn = "${updated.displayName} $paidNow ರೂಪಾಯಿ ಪಾವತಿಸಿದ್ದಾರೆ. ಬಾಕಿ ಸಾಲ ${updated.balanceRupees} ರೂಪಾಯಿ."
            )
        }
        return PosTurnResult(
            handled = true,
            spokenReply = reply,
            cardTitle = "Credit Settled: ₹$paidNow",
            cardSubtitle = "${updated.displayName} remaining ₹${updated.balanceRupees}",
            dbUpdated = true
        )
    }

    private fun tryParseRestock(s: String): PosTurnResult? {
        if (!containsAny(s, "added", "restock", "restocked", "bought", "received")) return null
        val item = findBestCatalogItem(s, store.getInventory()) ?: return null
        if (containsAny(s, "rupees", "rupee", "rs", "cash", "upi", "gpay") &&
            !containsAny(s, "packet", "packets", "stock", "restock", "bought")
        ) {
            return null
        }
        val qty = Regex("""\b(\d+)\b""").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        val updated = store.restockItem(item.id, qty, "Restocked $qty ${item.name}") ?: return null
        return PosTurnResult(
            handled = true,
            spokenReply = loc(
                en = "Added $qty to ${updated.name}. Stock is now ${updated.stockQty}.",
                ta = "${updated.name} $qty added. Ippo stock ${updated.stockQty}.",
                hi = "${updated.name} में $qty जोड़ दिया। अब स्टॉक ${updated.stockQty} है।",
                kn = "${updated.name} ಗೆ $qty ಸೇರಿಸಲಾಗಿದೆ. ಈಗ ಸ್ಟಾಕ್ ${updated.stockQty}."
            ),
            cardTitle = "Restocked +$qty ${updated.name}",
            cardSubtitle = "New stock: ${updated.stockQty}",
            dbUpdated = true
        )
    }

    private fun tryParseSale(s: String): PosTurnResult? {
        val inventory = store.getInventory()
        val lines = extractSaleLines(s, inventory)
        val explicitRupees = extractExplicitRupees(s)
        val paymentMode = detectPaymentMode(s)
        val customer = extractCustomerName(s, inventory, store.getCredits()) ?: ""

        if (lines.isEmpty() && explicitRupees == null) return null

        val computedTotal = lines.sumOf { it.quantity * it.unitSellRupees }
        val finalTotal = explicitRupees ?: computedTotal
        if (finalTotal <= 0) return null

        // If item isn't in catalog yet (e.g. "dosa 50 rupees add"), extract custom item name cleanly
        val baseSummary = if (lines.isNotEmpty()) {
            lines.joinToString(", ") { "${it.quantity} ${it.itemName}" }
        } else {
            extractCustomItemLabel(s) ?: "Quick Sale"
        }
        val summary = if (customer.isNotBlank()) "$baseSummary • $customer" else baseSummary
        val draft = PendingSaleDraft(
            lines = lines,
            customTotalRupees = explicitRupees,
            customerName = customer,
            summary = summary
        )

        if (paymentMode == null) {
            pendingDraft = draft
            val askReply = when (responseLanguage) {
                "ta" -> "Moththam $finalTotal rooba. Cash ah UPI ah?"
                "hi" -> "कुल $finalTotal रुपये। कैश या यूपीआई?"
                "kn" -> "ಒಟ್ಟು $finalTotal ರೂಪಾಯಿ. ಕ್ಯಾಶ್ ಅಥವಾ ಯುಪಿಐ?"
                else -> "Total is $finalTotal rupees. Cash or UPI?"
            }
            return PosTurnResult(
                handled = true,
                spokenReply = askReply,
                cardTitle = "$baseSummary • ₹$finalTotal",
                cardSubtitle = loc("Cash or UPI?", "Cash or UPI?", "कैश या यूपीआई?", "ಕ್ಯಾಶ್ ಅಥವಾ ಯುಪಿಐ?"),
                awaitingClarification = true
            )
        }

        pendingDraft = null
        val tx = store.recordSale(draft, paymentMode)
        val modeWord = paymentMode.lowercase(Locale.ROOT)
        val saleReply = formatSaleAddedReply(tx, modeWord)
        return PosTurnResult(
            handled = true,
            spokenReply = saleReply,
            cardTitle = "₹${tx.totalRupees} $paymentMode Added",
            cardSubtitle = "${tx.summary} • Profit ₹${tx.profitRupees}",
            dbUpdated = true
        )
    }

    private fun extractCustomItemLabel(s: String): String? {
        MenuVocabulary.findPreset(s)?.let { return it.canonicalName }
        val candidate = s
            .replace(Regex("""\b(?:\d+|rupees|rupee|rs|add|added|cash|upi|gpay|credit|udhari|sold|give|took|log|bill)\b"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        val firstWord = candidate.split(" ").firstOrNull { it.length >= 2 } ?: return null
        if (firstWord in NON_CUSTOMER_WORDS) return null
        return MenuVocabulary.canonicalizeItemName(firstWord)
    }

    private fun extractSaleLines(s: String, inventory: List<InventoryItemEntity>): List<SaleLineInput> {
        val tokens = s.split(" ").filter { it.isNotBlank() }
        val quantitiesByItem = LinkedHashMap<String, Pair<InventoryItemEntity, Int>>()
        var i = 0
        while (i < tokens.size) {
            val tok = tokens[i]
            val qtyCandidate = tok.toIntOrNull()
            if (qtyCandidate != null && qtyCandidate in 1..100 && i + 1 < tokens.size) {
                val nextTok = tokens[i + 1]
                if (nextTok in setOf("rupee", "rupees", "rs")) {
                    i += 2
                    continue
                }
                var matched: Pair<InventoryItemEntity, Int>? = null
                for (len in listOf(3, 2, 1)) {
                    if (i + len < tokens.size) {
                        val phrase = tokens.subList(i + 1, i + 1 + len).joinToString(" ")
                        val item = matchCatalogToken(phrase, inventory)
                        if (item != null) {
                            matched = item to len
                            break
                        }
                    }
                }
                if (matched != null) {
                    val (item, len) = matched
                    val prev = quantitiesByItem[item.name]?.second ?: 0
                    quantitiesByItem[item.name] = item to (prev + qtyCandidate)
                    i += 1 + len
                    continue
                }
            }
            val single = matchCatalogToken(tok, inventory)
            if (single != null) {
                val prevQty = quantitiesByItem[single.name]?.second ?: 0
                if (prevQty == 0) {
                    quantitiesByItem[single.name] = single to 1
                }
            }
            i++
        }
        return quantitiesByItem.values.map { (item, qty) ->
            SaleLineInput(
                itemName = item.name,
                quantity = qty,
                unitSellRupees = item.sellPriceRupees,
                unitCostRupees = item.costPriceRupees
            )
        }
    }

    private fun extractExplicitRupees(s: String): Int? {
        Regex("""\b(\d+)\s*(?:rupees|rupee|rs)\b""").find(s)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        Regex("""\b(?:log|logged|bill|total|rupees|rs|add)\s*(\d+)\b""").find(s)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        Regex("""\b(\d+)\s*(?:cash|upi|gpay|phonepe|paytm|udhari|credit)\b""").find(s)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        return null
    }

    private fun detectPaymentMode(s: String): String? {
        return when {
            containsAny(s, "upi", "u p i", "you p i", "you pi", "yupi", "upai", "gpay", "g pay", "google pay", "phonepe", "phone pe", "paytm", "online", "qr") -> "UPI"
            containsAny(s, "credit", "udhari", "udhar", "khata", "later", "due") -> "CREDIT"
            containsAny(s, "cash", "kash", "kesh") -> "CASH"
            else -> null
        }
    }

    private fun extractCustomerName(
        s: String,
        inventory: List<InventoryItemEntity>,
        credits: List<CreditCustomerEntity>
    ): String? {
        for (c in credits) {
            if (s.contains(c.displayName.lowercase(Locale.ROOT))) {
                return c.displayName
            }
        }
        Regex("""\b([a-z]{3,16})\s+(?:took|ordered|wants|want|gave|paid)\b""").find(s)?.let { m ->
            val cand = m.groupValues[1]
            if (cand !in NON_CUSTOMER_WORDS && matchCatalogToken(cand, inventory) == null) {
                return cand.replaceFirstChar { it.titlecase(Locale.ROOT) }
            }
        }
        Regex("""\b(?:for|to)\s+([a-z]{3,16})\b""").find(s)?.let { m ->
            val cand = m.groupValues[1]
            if (cand !in NON_CUSTOMER_WORDS && matchCatalogToken(cand, inventory) == null) {
                return cand.replaceFirstChar { it.titlecase(Locale.ROOT) }
            }
        }
        val first = s.split(" ").firstOrNull() ?: ""
        if (first.length in 3..16 && first.all { it in 'a'..'z' } &&
            first !in NON_CUSTOMER_WORDS && matchCatalogToken(first, inventory) == null &&
            !s.contains("rupees")
        ) {
            return first.replaceFirstChar { it.titlecase(Locale.ROOT) }
        }
        return null
    }

    private fun findBestCatalogItem(s: String, inventory: List<InventoryItemEntity>): InventoryItemEntity? {
        for (item in inventory.sortedByDescending { it.name.length }) {
            val aliases = item.aliases.split(",").map { it.trim() } + item.name.lowercase(Locale.ROOT)
            if (aliases.any { it.isNotBlank() && s.contains(it) }) {
                return item
            }
        }
        val words = s.split(" ").filter { it.length >= 3 }
        for (w in words) {
            matchCatalogToken(w, inventory)?.let { return it }
        }
        return null
    }

    private fun matchCatalogToken(phrase: String, inventory: List<InventoryItemEntity>): InventoryItemEntity? {
        val norm = phrase.trim().lowercase(Locale.ROOT)
        if (norm.length < 3 || norm in CATALOG_STOP_WORDS) return null
        for (item in inventory) {
            val aliases = item.aliases.split(",").map { it.trim() } + item.name.lowercase(Locale.ROOT)
            if (norm in aliases) return item
        }
        // Only apply Levenshtein fuzzy matching on longer words (>= 6 chars) to prevent
        // short chatter words like "but"/"ten"/"run" from false-matching "Bun"/"Tea".
        if (' ' !in norm && norm.length >= 6 && norm !in NON_CUSTOMER_WORDS) {
            val maxDist = if (norm.length >= 8) 2 else 1
            var bestItem: InventoryItemEntity? = null
            var bestDist = Int.MAX_VALUE
            for (item in inventory) {
                val aliases = item.aliases.split(",").map { it.trim() } + item.name.lowercase(Locale.ROOT)
                for (alias in aliases) {
                    if (' ' in alias || alias.length < 6) continue
                    val d = levenshtein(norm, alias)
                    if (d <= maxDist && d < bestDist) {
                        bestDist = d
                        bestItem = item
                    }
                }
            }
            return bestItem
        }
        return null
    }

    private fun containsAny(text: String, vararg needles: String): Boolean {
        return needles.any { text.contains(it) }
    }

    private fun loc(en: String, ta: String, hi: String, kn: String): String = when (responseLanguage) {
        "ta" -> ta
        "hi" -> hi
        "kn" -> kn
        else -> en
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                dp[j] = if (a[i - 1] == b[j - 1]) {
                    prev
                } else {
                    1 + min(prev, min(dp[j], dp[j - 1]))
                }
                prev = temp
            }
        }
        return dp[b.length]
    }
}
