package com.example.scanner

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.example.data.model.ParsedTransactionCandidate
import com.example.data.model.SourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SmsScanOutput(
    val messagesInspected: Int,
    val candidates: List<ParsedTransactionCandidate>
)

class SmsScanner(private val context: Context) {

    fun hasPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun scanInbox(defaultCurrency: String): SmsScanOutput = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext SmsScanOutput(0, emptyList())

        val ninetyDaysAgo = System.currentTimeMillis() - 90L * 24 * 60 * 60 * 1000
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE
        )

        val candidates = mutableListOf<ParsedTransactionCandidate>()
        var inspected = 0

        runCatching {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                projection,
                "${Telephony.Sms.DATE} >= ?",
                arrayOf(ninetyDaysAgo.toString()),
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(Telephony.Sms._ID)
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)

                while (cursor.moveToNext() && inspected < 1000) {
                    inspected++
                    val smsId = if (idIdx >= 0) cursor.getString(idIdx) else null
                    val sender = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else ""
                    val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else ""
                    val dateMillis = if (dateIdx >= 0) cursor.getLong(dateIdx) else System.currentTimeMillis()

                    OnDeviceTransactionParser.parse(
                        rawText = body,
                        sender = sender,
                        sourceType = SourceType.SMS,
                        referenceTimeMillis = dateMillis,
                        defaultCurrency = defaultCurrency,
                        externalMessageId = smsId
                    )?.let { candidates.add(it) }
                }
            }
        }

        SmsScanOutput(messagesInspected = inspected, candidates = candidates)
    }
}
