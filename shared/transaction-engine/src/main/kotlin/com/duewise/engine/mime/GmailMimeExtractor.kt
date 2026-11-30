package com.duewise.engine.mime

import com.duewise.engine.models.ExtractedEmailBodies
import com.duewise.engine.models.MimePayload
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.nio.charset.StandardCharsets
import java.util.Base64

object GmailMimeExtractor {

    private val blockBreakTags = setOf(
        "tr", "p", "div", "li", "h1", "h2", "h3", "h4", "h5", "h6",
        "table", "section", "article", "header", "footer", "blockquote", "br"
    )
    private val cellBreakTags = setOf("td", "th")
    private val ignoredSubtreeTags = setOf("head", "style", "script", "noscript", "title")

    /**
     * Decodes Gmail MIME payload parts and returns (primaryBody, secondaryBody),
     * matching Android GmailScanner's preference rules for plain vs HTML email bodies.
     */
    fun extractReadableBodies(payload: MimePayload?): Pair<String, String> {
        val extracted = extractStructuredBodies(payload)
        return extracted.primaryBody to extracted.secondaryBody
    }

    fun extractStructuredBodies(payload: MimePayload?): ExtractedEmailBodies {
        if (payload == null) return ExtractedEmailBodies("", "")
        val plainParts = mutableListOf<String>()
        val htmlParts = mutableListOf<String>()
        collectBodyParts(payload, plainParts, htmlParts)

        val joinedPlain = plainParts.joinToString("\n")
            .replace("\r\n", "\n")
            .trim()
        val joinedHtml = htmlParts.joinToString("\n").trim()
        val cleanedHtml = if (joinedHtml.isNotBlank()) cleanHtmlToReadableText(joinedHtml) else ""

        return when {
            joinedPlain.isBlank() -> ExtractedEmailBodies(cleanedHtml, "")
            cleanedHtml.isBlank() -> ExtractedEmailBodies(joinedPlain, "")
            cleanedHtml.length > joinedPlain.length * 1.3 && joinedPlain.length < 250 ->
                ExtractedEmailBodies(cleanedHtml, joinedPlain)
            else -> ExtractedEmailBodies(joinedPlain, cleanedHtml)
        }
    }

    fun decodeBase64Url(encoded: String): String? {
        if (encoded.isBlank()) return null
        val sanitized = encoded
            .replace("\r", "")
            .replace("\n", "")
            .replace(" ", "")
            .trim()
        return runCatching {
            val bytes = Base64.getUrlDecoder().decode(sanitized)
            String(bytes, StandardCharsets.UTF_8)
        }.getOrElse {
            // Fallback for standard Base64 payloads if any relay emits +/
            runCatching {
                val bytes = Base64.getDecoder().decode(sanitized)
                String(bytes, StandardCharsets.UTF_8)
            }.getOrNull()
        }
    }

    fun cleanHtmlToReadableText(rawHtml: String): String {
        if (rawHtml.isBlank()) return ""
        val doc = Jsoup.parse(rawHtml)
        doc.select("head, style, script, noscript, img, svg").remove()

        val root = doc.body()
        val sb = StringBuilder(rawHtml.length.coerceAtMost(16_384))
        var ignoredDepth = 0

        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                if (node is Element) {
                    val tag = node.normalName()
                    if (tag in ignoredSubtreeTags) {
                        ignoredDepth++
                        return
                    }
                    if (ignoredDepth == 0 && tag == "br") {
                        sb.append('\n')
                    }
                } else if (node is TextNode && ignoredDepth == 0) {
                    sb.append(node.wholeText)
                }
            }

            override fun tail(node: Node, depth: Int) {
                if (node is Element) {
                    val tag = node.normalName()
                    if (tag in ignoredSubtreeTags) {
                        ignoredDepth = (ignoredDepth - 1).coerceAtLeast(0)
                        return
                    }
                    if (ignoredDepth == 0) {
                        when (tag) {
                            in blockBreakTags -> sb.append('\n')
                            in cellBreakTags -> sb.append("  ")
                        }
                    }
                }
            }
        }, root)

        return sb.toString()
            .replace(Regex("""[\u200B-\u200D\uFEFF\uFFFC]"""), "")
            .replace("\r\n", "\n")
            .replace(Regex("""[ \t\u00A0]+"""), " ")
            .replace(Regex(""" *\n *"""), "\n")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    private fun collectBodyParts(
        payload: MimePayload,
        plainOut: MutableList<String>,
        htmlOut: MutableList<String>
    ) {
        val mime = payload.mimeType.orEmpty().lowercase()
        val data = payload.body?.data
        if (!data.isNullOrBlank()) {
            val decoded = decodeBase64Url(data)
            if (!decoded.isNullOrBlank()) {
                when {
                    mime.contains("text/plain") -> plainOut.add(decoded)
                    mime.contains("text/html") -> htmlOut.add(decoded)
                    mime.isBlank() && payload.parts.isEmpty() -> plainOut.add(decoded)
                }
            }
        }
        payload.parts.forEach { part -> collectBodyParts(part, plainOut, htmlOut) }
    }
}
