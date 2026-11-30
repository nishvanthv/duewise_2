package com.example.scanner

import com.example.data.model.ParsedTransactionCandidate
import com.example.data.model.SourceType
import java.util.TimeZone

/**
 * Android facade delegating transaction parsing to the shared Kotlin/JVM
 * :shared:transaction-engine module while preserving existing caller contracts.
 */
object OnDeviceTransactionParser {

    const val PARSER_VERSION = com.duewise.engine.parser.OnDeviceTransactionParser.PARSER_VERSION

    fun parse(
        rawText: String,
        sender: String,
        sourceType: SourceType,
        appDisplayName: String? = null,
        referenceTimeMillis: Long = System.currentTimeMillis(),
        defaultCurrency: String = "₹",
        externalMessageId: String? = null,
        timeZone: TimeZone = TimeZone.getDefault()
    ): ParsedTransactionCandidate? {
        return com.duewise.engine.parser.OnDeviceTransactionParser.parse(
            rawText = rawText,
            sender = sender,
            sourceType = sourceType,
            appDisplayName = appDisplayName,
            referenceTimeMillis = referenceTimeMillis,
            defaultCurrency = defaultCurrency,
            externalMessageId = externalMessageId,
            timeZone = timeZone
        )
    }
}
