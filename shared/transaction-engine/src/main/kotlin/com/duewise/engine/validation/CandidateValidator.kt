package com.duewise.engine.validation

import com.duewise.engine.models.ParsedTransactionCandidate
import com.duewise.engine.models.ValidationResult

object CandidateValidator {

    const val MIN_FLAT_TEXT_LENGTH = 14
    const val MAX_AMOUNT = 5_000_000.0

    fun isValidInputLength(flatText: String): Boolean {
        return flatText.length >= MIN_FLAT_TEXT_LENGTH
    }

    fun isValidAmount(amount: Double): Boolean {
        return amount > 0.0 && amount <= MAX_AMOUNT && !amount.isNaN() && !amount.isInfinite()
    }

    fun validateCandidate(candidate: ParsedTransactionCandidate): ValidationResult {
        if (candidate.title.isBlank()) {
            return ValidationResult.Invalid("Candidate title must not be blank.")
        }
        if (!isValidAmount(candidate.amount)) {
            return ValidationResult.Invalid("Candidate amount out of range: ${candidate.amount}")
        }
        if (candidate.currencySymbol.isBlank()) {
            return ValidationResult.Invalid("Candidate currency symbol must not be blank.")
        }
        if (candidate.sourceFingerprint.isBlank()) {
            return ValidationResult.Invalid("Candidate sourceFingerprint must not be blank.")
        }
        return ValidationResult.Valid
    }
}
