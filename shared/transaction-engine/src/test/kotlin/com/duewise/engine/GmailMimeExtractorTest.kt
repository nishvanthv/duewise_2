package com.duewise.engine

import com.duewise.engine.mime.GmailMimeExtractor
import com.duewise.engine.models.DueCategory
import com.duewise.engine.models.MimeBody
import com.duewise.engine.models.MimePayload
import com.duewise.engine.models.SourceType
import com.duewise.engine.parser.OnDeviceTransactionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class GmailMimeExtractorTest {

    private fun encodeUrlBase64(text: String, withoutPadding: Boolean = true): String {
        val encoder = if (withoutPadding) Base64.getUrlEncoder().withoutPadding() else Base64.getUrlEncoder()
        return encoder.encodeToString(text.toByteArray(StandardCharsets.UTF_8))
    }

    @Test
    fun extractsNestedMultipartAlternativeAndHtmlFallbackAndParsesBill() {
        val shortPlain = "View your statement online."
        val richHtml = """
            <html>
              <head><style>.hidden { display:none; }</style></head>
              <body>
                <script>alert('xss')</script>
                <svg><text>ignored</text></svg>
                <div><h2>HDFC Credit Card Statement</h2></div>
                <table>
                  <tr><td>Total Amount Due</td><td>&#8377;18,450.50</td></tr>
                  <tr><td>Minimum Amount Due</td><td>&#8377;920.00</td></tr>
                  <tr><td>Due Date</td><td>05 Dec 2026</td></tr>
                </table>
              </body>
            </html>
        """.trimIndent()

        val payload = MimePayload(
            mimeType = "multipart/mixed",
            parts = listOf(
                MimePayload(
                    mimeType = "multipart/related",
                    parts = listOf(
                        MimePayload(
                            mimeType = "multipart/alternative",
                            parts = listOf(
                                MimePayload(
                                    mimeType = "text/plain",
                                    body = MimeBody(data = encodeUrlBase64(shortPlain))
                                ),
                                MimePayload(
                                    mimeType = "text/html",
                                    body = MimeBody(data = encodeUrlBase64(richHtml))
                                )
                            )
                        )
                    )
                )
            )
        )

        val (primary, secondary) = GmailMimeExtractor.extractReadableBodies(payload)
        assertTrue(primary.contains("Total Amount Due"))
        assertTrue(primary.contains("₹18,450.50"))
        assertFalse(primary.contains("alert("))
        assertFalse(primary.contains(".hidden"))
        assertFalse(primary.contains("ignored"))
        assertEquals(shortPlain, secondary)

        val parsed = OnDeviceTransactionParser.parse(
            rawText = primary,
            sender = "alerts@hdfcbank.net · user@gmail.com",
            sourceType = SourceType.GMAIL
        )
        assertNotNull(parsed)
        assertEquals("HDFC Credit Card", parsed!!.title)
        assertEquals(18450.50, parsed.amount, 0.01)
        assertEquals(DueCategory.BILL, parsed.category)
    }

    @Test
    fun decodesUnpaddedUrlSafeBase64WithWhitespaceAndPreservesPlainPrimary() {
        val longPlain = """
            Dear Customer,
            Your BESCOM Electricity Bill for account 88291044 has been generated.
            Total Amount Due: Rs. 1,420.00
            Due Date: 30 Nov 2026. Please pay before the due date to avoid disconnection.
        """.trimIndent() + "\n" + "Thank you for using BESCOM online billing portal. ".repeat(5)

        val encodedWithLineBreaks = encodeUrlBase64(longPlain, withoutPadding = true)
            .chunked(24)
            .joinToString("\n")

        val payload = MimePayload(
            mimeType = "text/plain",
            body = MimeBody(data = encodedWithLineBreaks)
        )

        val (primary, secondary) = GmailMimeExtractor.extractReadableBodies(payload)
        assertTrue(primary.contains("BESCOM Electricity Bill"))
        assertEquals("", secondary)
    }

    @Test
    fun supportsStandardBase64FallbackAndMalformedInputs() {
        val text = "Total Amount Due: €49.99 on 15 Dec 2026"
        val stdBase64 = Base64.getEncoder().encodeToString(text.toByteArray(StandardCharsets.UTF_8))
        assertEquals(text, GmailMimeExtractor.decodeBase64Url(stdBase64))
        assertNull(GmailMimeExtractor.decodeBase64Url("   "))

        val (emptyPrimary, emptySecondary) = GmailMimeExtractor.extractReadableBodies(null)
        assertEquals("", emptyPrimary)
        assertEquals("", emptySecondary)
    }
}
