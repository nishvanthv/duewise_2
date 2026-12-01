package com.duewise.engine.finance

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.pow

data class EmiInstallment(
    val number: Int,
    val openingPrincipal: BigDecimal,
    val principal: BigDecimal,
    val interest: BigDecimal,
    val payment: BigDecimal,
    val closingPrincipal: BigDecimal
)

data class EmiSchedule(
    val monthlyPayment: BigDecimal,
    val totalInterest: BigDecimal,
    val totalPayment: BigDecimal,
    val installments: List<EmiInstallment>
)

object FinancialCalculators {
    private val moneyScale = 2

    fun emiSchedule(
        principal: BigDecimal,
        annualInterestRatePercent: BigDecimal,
        tenureMonths: Int
    ): EmiSchedule {
        require(principal > BigDecimal.ZERO) { "Principal must be positive" }
        require(annualInterestRatePercent >= BigDecimal.ZERO) { "Interest rate cannot be negative" }
        require(tenureMonths > 0) { "Tenure must be positive" }

        val monthlyRate = annualInterestRatePercent
            .divide(BigDecimal("1200"), 16, RoundingMode.HALF_EVEN)
        val payment = if (monthlyRate.compareTo(BigDecimal.ZERO) == 0) {
            principal.divide(BigDecimal(tenureMonths), 16, RoundingMode.HALF_EVEN)
        } else {
            val factor = (BigDecimal.ONE + monthlyRate).toDouble().pow(tenureMonths)
            principal.multiply(monthlyRate)
                .multiply(BigDecimal.valueOf(factor))
                .divide(BigDecimal.valueOf(factor - 1.0), 16, RoundingMode.HALF_EVEN)
        }

        var balance = principal
        val rows = (1..tenureMonths).map { number ->
            val opening = balance
            val interest = opening.multiply(monthlyRate).setScale(moneyScale, RoundingMode.HALF_EVEN)
            val scheduledPrincipal = payment.subtract(interest)
            val appliedPrincipal = if (number == tenureMonths) opening else scheduledPrincipal
            val actualPayment = appliedPrincipal.add(interest)
            balance = opening.subtract(appliedPrincipal).max(BigDecimal.ZERO)
            EmiInstallment(
                number = number,
                openingPrincipal = opening.money(),
                principal = appliedPrincipal.money(),
                interest = interest,
                payment = actualPayment.money(),
                closingPrincipal = balance.money()
            )
        }
        val totalPayment = rows.sumOf { it.payment }.money()
        return EmiSchedule(
            monthlyPayment = rows.first().payment,
            totalInterest = rows.sumOf { it.interest }.money(),
            totalPayment = totalPayment,
            installments = rows
        )
    }

    fun fixedDepositMaturity(
        principal: BigDecimal,
        annualInterestRatePercent: BigDecimal,
        tenureMonths: Int,
        compoundingPeriodsPerYear: Int = 4
    ): BigDecimal {
        require(principal > BigDecimal.ZERO) { "Principal must be positive" }
        require(annualInterestRatePercent >= BigDecimal.ZERO) { "Interest rate cannot be negative" }
        require(tenureMonths > 0) { "Tenure must be positive" }
        require(compoundingPeriodsPerYear > 0) { "Compounding frequency must be positive" }
        val rate = annualInterestRatePercent.toDouble() / 100.0
        val years = tenureMonths.toDouble() / 12.0
        val maturity = principal.toDouble() * (1.0 + rate / compoundingPeriodsPerYear)
            .pow(compoundingPeriodsPerYear * years)
        return BigDecimal.valueOf(maturity).money()
    }

    private fun BigDecimal.money(): BigDecimal = setScale(moneyScale, RoundingMode.HALF_EVEN)
}
