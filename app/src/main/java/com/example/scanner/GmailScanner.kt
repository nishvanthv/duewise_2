package com.example.scanner

import android.util.Base64
import androidx.core.text.HtmlCompat
import com.example.data.model.ParsedTransactionCandidate
import com.example.data.model.SourceType
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class GmailMessageListResponse(
    val messages: List<GmailMessageRef>? = null,
    val nextPageToken: String? = null
)

@JsonClass(generateAdapter = true)
data class GmailMessageRef(
    val id: String
)

@JsonClass(generateAdapter = true)
data class GmailMessageDetailResponse(
    val id: String,
    val snippet: String? = null,
    val internalDate: String? = null,
    val payload: GmailPayload? = null
)

@JsonClass(generateAdapter = true)
data class GmailPayload(
    val mimeType: String? = null,
    val headers: List<GmailHeader>? = null,
    val body: GmailBody? = null,
    val parts: List<GmailPayload>? = null
)

@JsonClass(generateAdapter = true)
data class GmailHeader(
    val name: String,
    val value: String
)

@JsonClass(generateAdapter = true)
data class GmailBody(
    val data: String? = null
)

private interface GmailRestApi {
    @GET("gmail/v1/users/me/messages")
    suspend fun listMessages(
        @Header("Authorization") authHeader: String,
        @Query("q") query: String,
        @Query("maxResults") maxResults: Int = 100,
        @Query("includeSpamTrash") includeSpamTrash: Boolean = false,
        @Query("pageToken") pageToken: String? = null
    ): GmailMessageListResponse

    @GET("gmail/v1/users/me/messages/{id}")
    suspend fun getMessage(
        @Header("Authorization") authHeader: String,
        @Path("id") id: String,
        @Query("format") format: String = "full"
    ): GmailMessageDetailResponse
}

data class GmailScanOutput(
    val emailsInspected: Int,
    val candidates: List<ParsedTransactionCandidate>
)

class GmailScanner {
    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val gmailApi: GmailRestApi = Retrofit.Builder()
        .baseUrl("https://gmail.googleapis.com/")
        .client(okHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(GmailRestApi::class.java)

    suspend fun scanInbox(
        accountEmail: String,
        accessToken: String,
        allInboxMode: Boolean,
        defaultCurrency: String
    ): GmailScanOutput = withContext(Dispatchers.IO) {
        val authHeader = "Bearer $accessToken"
        val queries = if (allInboxMode) {
            listOf(
                "newer_than:30d" to 100,
                "newer_than:90d (due OR bill OR statement OR invoice OR subscription OR renew OR autopay OR mandate OR emi OR \"cash on delivery\" OR cod OR payable OR payment)" to 100
            )
        } else {
            listOf(
                "newer_than:60d -category:promotions -category:social" to 60,
                "newer_than:90d (due OR bill OR statement OR invoice OR subscription OR renew OR autopay OR mandate OR emi OR payable) -category:promotions -category:social" to 60
            )
        }

        val uniqueRefs = linkedMapOf<String, GmailMessageRef>()
        for ((query, pageSize) in queries) {
            val listResponse = gmailApi.listMessages(
                authHeader = authHeader,
                query = query,
                maxResults = pageSize,
                includeSpamTrash = false,
                pageToken = null
            )
            listResponse.messages.orEmpty().forEach { ref ->
                uniqueRefs.putIfAbsent(ref.id, ref)
            }
        }

        val messageRefs = uniqueRefs.values.toList()
        val candidates = mutableListOf<ParsedTransactionCandidate>()
        var inspected = 0

        for (batch in messageRefs.chunked(8)) {
            val details = coroutineScope {
                batch.map { ref ->
                    async {
                        runCatching {
                            gmailApi.getMessage(authHeader = authHeader, id = ref.id)
                        }.getOrNull()
                    }
                }.awaitAll()
            }

            for (detail in details) {
                if (detail == null) continue
                inspected++

                val headers = detail.payload?.headers.orEmpty()
                val subject = headers.firstOrNull { it.name.equals("Subject", ignoreCase = true) }?.value.orEmpty()
                val from = headers.firstOrNull { it.name.equals("From", ignoreCase = true) }?.value.orEmpty()
                val (primaryBody, secondaryBody) = extractReadableBodies(detail.payload)
                val refMillis = detail.internalDate?.toLongOrNull() ?: System.currentTimeMillis()
                val senderLabel = if (from.isNotBlank()) "$from · $accountEmail" else accountEmail
                val snippet = detail.snippet.orEmpty()

                val primaryCombined = listOf(subject, primaryBody, snippet)
                    .filter { it.isNotBlank() }
                    .joinToString("\n")

                var parsed = OnDeviceTransactionParser.parse(
                    rawText = primaryCombined,
                    sender = senderLabel,
                    sourceType = SourceType.GMAIL,
                    referenceTimeMillis = refMillis,
                    defaultCurrency = defaultCurrency,
                    externalMessageId = "${accountEmail}_${detail.id}"
                )

                if (parsed == null && secondaryBody.isNotBlank()) {
                    val secondaryCombined = listOf(subject, secondaryBody, snippet)
                        .filter { it.isNotBlank() }
                        .joinToString("\n")
                    parsed = OnDeviceTransactionParser.parse(
                        rawText = secondaryCombined,
                        sender = senderLabel,
                        sourceType = SourceType.GMAIL,
                        referenceTimeMillis = refMillis,
                        defaultCurrency = defaultCurrency,
                        externalMessageId = "${accountEmail}_${detail.id}"
                    )
                }

                parsed?.let { candidates.add(it) }
            }
        }

        GmailScanOutput(emailsInspected = inspected, candidates = candidates)
    }

    private fun extractReadableBodies(payload: GmailPayload?): Pair<String, String> {
        if (payload == null) return "" to ""
        val plainParts = mutableListOf<String>()
        val htmlParts = mutableListOf<String>()
        collectBodyParts(payload, plainParts, htmlParts)

        val joinedPlain = plainParts.joinToString("\n")
            .replace("\r\n", "\n")
            .trim()
        val joinedHtml = htmlParts.joinToString("\n").trim()
        val cleanedHtml = if (joinedHtml.isNotBlank()) cleanHtmlToReadableText(joinedHtml) else ""

        return when {
            joinedPlain.isBlank() -> cleanedHtml to ""
            cleanedHtml.isBlank() -> joinedPlain to ""
            cleanedHtml.length > joinedPlain.length * 1.3 && joinedPlain.length < 250 -> cleanedHtml to joinedPlain
            else -> joinedPlain to cleanedHtml
        }
    }

    private fun cleanHtmlToReadableText(rawHtml: String): String {
        val withoutNoise = rawHtml
            .replace(Regex("""(?is)<head\b[^>]*>.*?</head>"""), "\n")
            .replace(Regex("""(?is)<style\b[^>]*>.*?</style>"""), "\n")
            .replace(Regex("""(?is)<script\b[^>]*>.*?</script>"""), "\n")
            .replace(Regex("""(?is)<!--.*?-->"""), " ")
            .replace(Regex("""(?is)<img\b[^>]*>"""), " ")
            .replace(Regex("""(?i)</(?:tr|p|div|li|h[1-6]|table|section|article)\s*>|<br\s*/?>"""), "\n")
            .replace(Regex("""(?i)</(?:td|th)\s*>"""), "  ")

        return HtmlCompat.fromHtml(withoutNoise, HtmlCompat.FROM_HTML_MODE_COMPACT)
            .toString()
            .replace(Regex("""[\u200B-\u200D\uFEFF\uFFFC]"""), "")
            .replace("\r\n", "\n")
            .replace(Regex("""[ \t\u00A0]+"""), " ")
            .replace(Regex(""" *\n *"""), "\n")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    private fun collectBodyParts(
        payload: GmailPayload,
        plainOut: MutableList<String>,
        htmlOut: MutableList<String>
    ) {
        val mime = payload.mimeType.orEmpty().lowercase()
        val data = payload.body?.data
        if (!data.isNullOrBlank()) {
            val decoded = runCatching {
                String(Base64.decode(data, Base64.URL_SAFE or Base64.NO_WRAP))
            }.getOrNull()
            if (!decoded.isNullOrBlank()) {
                when {
                    mime.contains("text/plain") -> plainOut.add(decoded)
                    mime.contains("text/html") -> htmlOut.add(decoded)
                    mime.isBlank() && payload.parts.isNullOrEmpty() -> plainOut.add(decoded)
                }
            }
        }
        payload.parts?.forEach { part -> collectBodyParts(part, plainOut, htmlOut) }
    }
}
