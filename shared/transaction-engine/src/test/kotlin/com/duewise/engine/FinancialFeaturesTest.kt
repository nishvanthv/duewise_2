package com.duewise.engine

import com.duewise.engine.finance.FinancialCalculators
import com.duewise.engine.imports.CsvFinancialStatementParser
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FinancialFeaturesTest {
    @Test
    fun `zero interest EMI amortizes exactly`() {
        val schedule = FinancialCalculators.emiSchedule(BigDecimal("12000"), BigDecimal.ZERO, 12)
        assertEquals(BigDecimal("1000.00"), schedule.monthlyPayment)
        assertEquals(BigDecimal("0.00"), schedule.totalInterest)
        assertEquals(BigDecimal("12000.00"), schedule.totalPayment)
        assertEquals(BigDecimal.ZERO.setScale(2), schedule.installments.last().closingPrincipal)
    }

    @Test
    fun `fixed deposit compounds quarterly`() {
        val maturity = FinancialCalculators.fixedDepositMaturity(BigDecimal("100000"), BigDecimal("8"), 12)
        assertEquals(BigDecimal("108243.22"), maturity)
    }

    @Test
    fun `CSV parser supports quoted commas and reports bad rows`() {
        val result = CsvFinancialStatementParser.parse(
            "Date,Description,Amount,Currency,Reference\n" +
                "2026-01-01,\"Rent, January\",15000,INR,r-1\n" +
                "bad,missing,not-a-number,INR,r-2"
        )
        assertEquals(1, result.rows.size)
        assertEquals("Rent, January", result.rows.single().description)
        assertEquals(1, result.errors.size)
        assertTrue(result.errors.single().startsWith("Row 3"))
    }
}
