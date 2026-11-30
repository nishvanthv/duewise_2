package com.duewise.engine.parser

import com.duewise.engine.amount.AmountExtractor
import com.duewise.engine.classification.TransactionClassifier
import com.duewise.engine.dates.DueDateExtractor
import com.duewise.engine.fingerprints.FingerprintGenerator
import com.duewise.engine.fingerprints.ReferenceKeyExtractor
import com.duewise.engine.models.ParsedTransactionCandidate
import com.duewise.engine.models.SourceType
import com.duewise.engine.models.TransactionParseInput
import com.duewise.engine.models.ValidationResult
import com.duewise.engine.normalization.TextNormalizer
import com.duewise.engine.validation.CandidateValidator
import java.util.TimeZone

object OnDeviceTransactionParser {

    const val PARSER_VERSION = 5

    fun parse(
        input: TransactionParseInput,
        timeZone: TimeZone = TimeZone.getDefault()
    ): ParsedTransactionCandidate? {
        return parse(
            rawText = input.rawText,
            sender = input.sender,
            sourceType = input.sourceType,
            appDisplayName = input.appDisplayName,
            referenceTimeMillis = input.referenceTimeMillis,
            defaultCurrency = input.defaultCurrency,
            externalMessageId = input.externalMessageId,
            timeZone = timeZone
        )
    }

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
        val structuredText = TextNormalizer.prepareStructuredText(rawText)
        val flatText = TextNormalizer.flattenText(structuredText)
        if (!CandidateValidator.isValidInputLength(flatText)) return null

        // 1. Always reject OTP / verification noise
        if (TransactionClassifier.isOtpNoise(flatText)) return null

        val hasStrongAnchor = TransactionClassifier.hasStrongObligationAnchor(flatText)
        if (TransactionClassifier.isHardPromoRejected(flatText, hasStrongAnchor)) {
            return null
        }

        if (TransactionClassifier.isPastOrSettledRejected(flatText)) {
            return null
        }

        // 2. Classify strictly based on verified obligation signals
        val category = TransactionClassifier.classifyCategory(flatText) ?: return null

        // Reject marketing pitches that use soft promo hooks without an authentic billing/due anchor
        if (TransactionClassifier.isSoftPromoRejected(flatText, hasStrongAnchor)) {
            return null
        }

        // 3. Extract positive non-zero payment amount using sentence-aware context scoring
        val bestAmount = AmountExtractor.extractBestAmountCandidate(structuredText, defaultCurrency) ?: return null
        if (!CandidateValidator.isValidAmount(bestAmount.amount)) return null

        val title = TransactionClassifier.extractTitle(
            text = flatText,
            sender = sender,
            sourceType = sourceType,
            appDisplayName = appDisplayName,
            category = category
        )

        val dueDateMillis = DueDateExtractor.extractDueDateMillis(
            text = flatText,
            referenceTimeMillis = referenceTimeMillis,
            category = category,
            timeZone = timeZone
        )
        val billingCycle = TransactionClassifier.inferBillingCycle(flatText, category)
        val fingerprint = FingerprintGenerator.buildFingerprint(
            category = category,
            title = title,
            amount = bestAmount.amount,
            dueDateMillis = dueDateMillis,
            text = flatText,
            externalMessageId = externalMessageId
        )

        val focusedSnippet = TextNormalizer.extractFocusedSnippet(
            structuredText = structuredText,
            matchStart = bestAmount.startIndex,
            matchEnd = bestAmount.endIndex
        )

        val referenceKeys = ReferenceKeyExtractor.extractReferenceKeys(flatText)

        val candidate = ParsedTransactionCandidate(
            title = title,
            amount = bestAmount.amount,
            currencySymbol = bestAmount.currencySymbol,
            category = category,
            dueDateMillis = dueDateMillis,
            billingCycle = billingCycle,
            sourceType = sourceType,
            sourceSender = sender.ifBlank { appDisplayName.orEmpty() },
            rawSnippet = focusedSnippet,
            sourceFingerprint = fingerprint,
            referenceKeys = referenceKeys,
            messageTimeMillis = referenceTimeMillis
        )

        return if (CandidateValidator.validateCandidate(candidate) is ValidationResult.Valid) {
            candidate
        } else {
            null
        }
    }
}
