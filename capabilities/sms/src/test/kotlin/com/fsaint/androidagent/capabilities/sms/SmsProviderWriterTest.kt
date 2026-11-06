package com.fsaint.androidagent.capabilities.sms

import com.fsaint.androidagent.model.AgentEvent
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SmsProviderWriterTest {
    private data class Row(val box: SmsBox, val address: String, val body: String, val timestampMs: Long, val subscriptionId: Int?)

    private val rows = mutableListOf<Row>()
    private val provider = SmsProviderPort { box, address, body, ts, sub -> rows += Row(box, address, body, ts, sub); true }
    private val published = mutableListOf<AgentEvent>()
    private val sink = object : SmsEventSink { override fun publish(event: AgentEvent) { published += event } }

    @Test
    fun receivedSmsIsPersistedBeforeDispatch() {
        val throwing = object : SmsEventSink { override fun publish(event: AgentEvent) = error("dispatch failed") }

        runCatching { persistAndPublish(DELIVER, listOf(InboundSms("+14155550100", "hello", 1_000)), 2, provider, throwing) }

        assertEquals(listOf(Row(SmsBox.INBOX, "+14155550100", "hello", 1_000, 2)), rows)
    }

    @Test
    fun multipartSmsIsPersistedOnceConcatenated() {
        persistAndPublish(DELIVER, listOf(InboundSms("+14155550100", "part one ", 1_000), InboundSms("+14155550100", "part two", 1_000)), null, provider, sink)

        assertEquals(listOf(Row(SmsBox.INBOX, "+14155550100", "part one part two", 1_000, null)), rows)
        assertEquals(listOf("sms:default:1000:+14155550100:0", "sms:default:1000:+14155550100:1"), published.map { it.id })
    }

    @Test
    fun smsReceivedActionDoesNotPersist() {
        persistAndPublish(RECEIVED, listOf(InboundSms("+14155550100", "hello", 1_000)), null, provider, sink)

        assertTrue(rows.isEmpty())
        assertEquals(1, published.size)
    }

    @Test
    fun sentReplyIsPersistedToSentOnSubmit() {
        assertTrue(persistSentResult(provider, resultOk = true, destination = "+14155550100", body = "reply", timestampMs = 2_000, subscriptionId = null))
        assertEquals(listOf(Row(SmsBox.SENT, "+14155550100", "reply", 2_000, null)), rows)
    }

    @Test
    fun failedSendIsNotPersisted() {
        persistSentResult(provider, resultOk = false, destination = "+14155550100", body = "reply", timestampMs = 2_000, subscriptionId = null)

        assertTrue(rows.isEmpty())
    }

    private companion object {
        const val DELIVER = "android.provider.Telephony.SMS_DELIVER"
        const val RECEIVED = "android.provider.Telephony.SMS_RECEIVED"
    }
}
