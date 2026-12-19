package com.fsaint.androidagent.capabilities.sms

import android.content.ContentValues
import android.content.Context
import android.provider.Telephony
import android.util.Log
import com.fsaint.androidagent.model.AgentEvent

enum class SmsBox { INBOX, SENT }

/** Writes messages to the system SMS provider; the default SMS app is responsible for this. */
fun interface SmsProviderPort {
    fun insert(box: SmsBox, address: String, body: String, timestampMs: Long, subscriptionId: Int?): Boolean
}

class ContentResolverSmsProvider(private val context: Context) : SmsProviderPort {
    override fun insert(box: SmsBox, address: String, body: String, timestampMs: Long, subscriptionId: Int?): Boolean = try {
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, timestampMs)
            put(Telephony.Sms.READ, if (box == SmsBox.INBOX) 0 else 1)
            put(Telephony.Sms.SEEN, if (box == SmsBox.INBOX) 0 else 1)
            subscriptionId?.let { put(Telephony.Sms.SUBSCRIPTION_ID, it) }
        }
        val uri = if (box == SmsBox.INBOX) Telephony.Sms.Inbox.CONTENT_URI else Telephony.Sms.Sent.CONTENT_URI
        context.contentResolver.insert(uri, values) != null
    } catch (error: Exception) {
        Log.e("DarkLordSms", "provider insert failed box=$box: ${error::class.simpleName}")
        false
    }
}

internal data class InboundSms(val sender: String, val body: String, val timestampMs: Long)

/**
 * Persists a delivered message before handing its PDUs to the agent, so a dispatch failure can
 * never lose the text. Only SMS_DELIVER (default-app delivery) persists; SMS_RECEIVED is a
 * broadcast copy and writing it too would duplicate the message.
 */
internal fun persistAndPublish(action: String, messages: List<InboundSms>, subscriptionId: Int?, provider: SmsProviderPort, sink: SmsEventSink) {
    if (action == Telephony.Sms.Intents.SMS_DELIVER_ACTION) {
        messages.groupBy { it.sender }.forEach { (sender, parts) ->
            provider.insert(SmsBox.INBOX, sender, parts.joinToString("") { it.body }, parts.first().timestampMs, subscriptionId)
        }
    }
    // One broadcast is one text: its PDUs are the carrier's fragments, not separate messages.
    messages.groupBy { it.sender }.map { (sender, parts) ->
        InboundSms(sender, parts.joinToString("") { it.body }, parts.first().timestampMs)
    }.forEach { message ->
        val source = message.sender.ifBlank { UNKNOWN_SMS_SOURCE }
        sink.publish(
            AgentEvent(
                id = inboundEventId(subscriptionId, message.timestampMs, source, message.body),
                type = "sms.received",
                source = source,
                occurredAtEpochMs = message.timestampMs,
                payload = mapOf(
                    "sender" to message.sender,
                    "body" to message.body,
                    "subscriptionId" to (subscriptionId?.toString() ?: ""),
                ),
            ),
        )
    }
}

/** Records an outgoing reply in Sent once the radio reports it left the phone. */
internal fun persistSentResult(provider: SmsProviderPort, resultOk: Boolean, destination: String, body: String, timestampMs: Long, subscriptionId: Int?): Boolean =
    resultOk && provider.insert(SmsBox.SENT, destination, body, timestampMs, subscriptionId)
