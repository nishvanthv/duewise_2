package com.duewise.engine.fingerprints

import com.duewise.engine.dates.DueDateExtractor
import com.duewise.engine.models.DueCategory
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

object FingerprintGenerator {

    private val orderIdRegex = Regex(
        """(?i)(?:order|ord|awb|inv|invoice)\s*(?:no\.?|number|id|#|:)?\s*([A-Z0-9-]{5,18})"""
    )
    private val nonAlnumLowerRegex = Regex("""[^a-z0-9]""")

    fun buildFingerprint(
        category: DueCategory,
        title: String,
        amount: Double,
        dueDateMillis: Long?,
        text: String,
        externalMessageId: String?
    ): String {
        val normalizedTitle = title.lowercase(Locale.ROOT).replace(nonAlnumLowerRegex, "")
        val roundedAmount = (amount * 100).toLong()
        val orderRef = orderIdRegex.find(text)?.groupValues?.getOrNull(1)?.uppercase(Locale.ROOT)
        val dateBucket = dueDateMillis?.let { (it / DueDateExtractor.DAY_MILLIS).toString() }
            ?: orderRef
            ?: externalMessageId
            ?: "nodate"
        val raw = "${category.name}|$normalizedTitle|$roundedAmount|$dateBucket"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }
}
