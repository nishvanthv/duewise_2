package com.duewise.engine.normalization

import java.util.Locale

object MerchantNormalizer {

    val genericMessagingApps = setOf(
        "gmail", "outlook", "microsoft outlook", "yahoo mail", "spark", "proton mail",
        "thunderbird", "blue mail", "aqua mail", "mail", "email", "messages",
        "google messages", "samsung messages", "sms organizer", "truecaller"
    )

    val knownSubscriptions = listOf(
        "Netflix", "Spotify", "YouTube Premium", "YouTube Music", "Amazon Prime", "Prime Video",
        "Apple One", "Apple Music", "Apple TV+", "iCloud+", "iCloud", "Google One", "Google Play",
        "Disney+ Hotstar", "Hotstar", "Disney+", "ChatGPT", "OpenAI", "Claude", "Gemini",
        "Adobe", "Canva", "Notion", "Figma", "Microsoft 365", "Office 365", "Xbox Game Pass",
        "PlayStation Plus", "Audible", "Dropbox", "Crunchyroll", "LinkedIn Premium",
        "Swiggy One", "Zomato Gold", "Cult.fit", "SonyLIV", "Zee5", "JioCinema", "Prime"
    )

    val knownBillers = listOf(
        "HDFC Bank", "HDFC Credit Card", "ICICI Bank", "ICICI Credit Card", "SBI Card",
        "Axis Bank", "Kotak", "American Express", "Amex", "Citi", "HSBC", "IDFC First",
        "OneCard", "Simpl", "LazyPay", "Amazon Pay Later", "Flipkart Pay Later",
        "Airtel", "JioFiber", "Jio", "Vi Postpaid", "ACT Fibernet", "BSNL",
        "BESCOM", "Tata Power", "Adani Electricity", "MSEDCL", "LIC", "Bajaj Finserv"
    )

    val knownMerchants = listOf(
        "Amazon", "Flipkart", "Myntra", "Meesho", "Ajio", "Nykaa", "Swiggy", "Zomato",
        "Blinkit", "Zepto", "BigBasket", "JioMart", "Tata Cliq", "Croma", "Reliance Digital",
        "Delhivery", "Blue Dart", "Ekart", "Xpressbees", "Ecom Express", "Shadowfax", "DTDC"
    )

    val planModifiers = listOf(
        "Duo", "Family", "Individual", "Student", "Standard", "Premium", "Basic",
        "Mobile", "Pro", "Plus", "Ultra", "One", "Gold", "Black", "Annual", "Monthly",
        "100GB", "200GB", "2TB", "50GB"
    )

    private val genericEmailDomains = setOf(
        "gmail", "yahoo", "outlook", "hotmail", "icloud", "live", "msn",
        "proton", "protonmail", "mail", "ymail", "rediffmail", "aol"
    )

    private val genericSenderWords = setOf(
        "manualentry", "sharedemail", "pastedtext", "unknown", "noreply",
        "donotreply", "alerts", "alert", "info", "support", "notification",
        "notifications", "updates", "billing", "ebill", "mailer", "email",
        "bank", "card", "credit", "debit", "pay", "payment", "payments",
        "india", "online", "order", "orders", "bill", "bills", "statement",
        "monthly", "annual", "yearly", "weekly", "service", "services",
        "customer", "care", "upcoming", "subscription", "active", "cash",
        "delivery", "cod", "codorder", "postpaid", "electricity"
    )

    private val senderStemAliases = mapOf(
        "hdfcbk" to "hdfc",
        "hdfcbank" to "hdfc",
        "hdfccreditcard" to "hdfc",
        "icicib" to "icici",
        "icicibank" to "icici",
        "icicicreditcard" to "icici",
        "axisbk" to "axis",
        "axisbank" to "axis",
        "kotakb" to "kotak",
        "kotakbank" to "kotak",
        "sbicrd" to "sbi",
        "sbicard" to "sbi",
        "sbiinb" to "sbi",
        "idfcfirst" to "idfc",
        "idfcfirstbank" to "idfc",
        "amz" to "amazon",
        "amzn" to "amazon",
        "amazonpay" to "amazon",
        "amazonin" to "amazon",
        "flpkrt" to "flipkart",
        "flipkartpaylater" to "flipkart",
        "airtl" to "airtel",
        "airtelpayments" to "airtel",
        "ntflx" to "netflix",
        "sptfy" to "spotify",
        "jiofiber" to "jio",
        "tatapower" to "tatapower",
        "bescom" to "bescom",
        "msedcl" to "msedcl",
        "youtubepremium" to "youtube",
        "youtubemusic" to "youtube",
        "primevideo" to "amazonprime",
        "disneyhotstar" to "hotstar"
    )

    private val trailingNoiseTokens = listOf(
        "creditcard", "codorder", "postpaid", "electricity", "payments", "payment",
        "alerts", "alert", "noreply", "billing", "updates", "mailer", "support",
        "service", "services", "monthly", "annual", "yearly", "weekly",
        "individual", "standard", "premium", "family", "mobile", "student",
        "order", "bill", "bank", "india", "card", "plus", "duo", "pro", "one"
    )

    fun extractSenderKeys(sender: String, title: String): Set<String> {
        val keys = linkedSetOf<String>()

        val cleanedSender = sender.substringBefore("·").trim()
        if (cleanedSender.isNotBlank()) {
            val displayPart = cleanedSender.substringBefore("<").trim().removeSurrounding("\"")
            if (displayPart.isNotBlank() && !displayPart.contains("@")) {
                addTokensForPhrase(displayPart, keys)
            }

            if (cleanedSender.contains("@")) {
                val afterAt = cleanedSender.substringAfter("@").substringBefore(">").lowercase(Locale.ROOT)
                val domainLabels = afterAt.split(".").filter {
                    it.isNotBlank() && it !in setOf("com", "in", "co", "net", "org", "io", "app", "uk", "us", "gov")
                }
                domainLabels.forEach { label ->
                    if (label !in genericEmailDomains && label !in genericSenderWords) {
                        addTokensForPhrase(label, keys)
                    }
                }
            }
        }

        if (title.isNotBlank()) {
            addTokensForPhrase(title, keys)
        }

        return keys
    }

    fun sendersOverlap(keysA: Set<String>, keysB: Set<String>): Boolean {
        if (keysA.isEmpty() || keysB.isEmpty()) return false
        if ((keysA intersect keysB).isNotEmpty()) return true
        return keysA.any { a ->
            a.length >= 4 && keysB.any { b ->
                b.length >= 4 && (a.startsWith(b) || b.startsWith(a))
            }
        }
    }

    private fun addTokensForPhrase(phrase: String, out: MutableSet<String>) {
        val strippedDlt = TextNormalizer.stripDltSenderAffixes(phrase)
        val joined = strippedDlt.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]"""), "")
        addStemmedVariants(joined, out)

        strippedDlt.split(Regex("""[^A-Za-z0-9]+"""))
            .map { it.lowercase(Locale.ROOT) }
            .filter { it.length >= 3 }
            .forEach { word -> addStemmedVariants(word, out) }
    }

    private fun addStemmedVariants(token: String, out: MutableSet<String>) {
        if (token.length < 3 || token in genericSenderWords) return

        val canonical = senderStemAliases[token] ?: token
        if (canonical !in genericSenderWords) {
            out.add(canonical)
        }

        var stem = canonical
        for (suffix in trailingNoiseTokens) {
            if (stem.length > suffix.length + 2 && stem.endsWith(suffix)) {
                stem = stem.removeSuffix(suffix)
            }
        }
        val mappedStem = senderStemAliases[stem] ?: stem
        if (mappedStem.length >= 3 && mappedStem !in genericSenderWords) {
            out.add(mappedStem)
        }
    }
}
