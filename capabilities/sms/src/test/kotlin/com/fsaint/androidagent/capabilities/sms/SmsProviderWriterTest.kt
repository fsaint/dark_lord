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
        assertEquals(listOf("part one part two"), published.map { it.payload["body"] })
    }

    @Test
    fun differentTextsInTheSameSecondAreSeparateMessagesButRedeliveryIsNot() {
        listOf("first", "second", "second").forEach {
            persistAndPublish(DELIVER, listOf(InboundSms("+14155550100", it, 1_000)), null, provider, sink)
        }

        assertEquals(2, published.map { it.id }.toSet().size)
    }

    @Test
    fun everyTextIsHandledExactlyOnceWhicheverAppIsTheDefault() {
        assertEquals(listOf(DELIVER), listOf(DELIVER, RECEIVED).filter { shouldHandleInbound(it, isDefaultSmsApp = true) })
        // Android does not send SMS_DELIVER to an app that is not the default.
        assertTrue(shouldHandleInbound(RECEIVED, isDefaultSmsApp = false))
        assertTrue(!shouldHandleInbound("other", isDefaultSmsApp = false))
    }

    @Test
    fun longReplyIsCutAtTheSmsLimitAndSaysSo() {
        assertEquals("short", boundedSmsBody("short"))
        val cut = boundedSmsBody("word ".repeat(1_000))
        assertTrue(cut.length <= MAX_SMS_REPLY_CHARS)
        assertTrue(cut.endsWith("ask for the rest)"))
    }

    @Test
    fun replyCountsAsSentOnlyWhenEveryPartWasSent() {
        val ok = SmsPartTracker(2)
        assertEquals(null, ok.record(true)); assertEquals(true, ok.record(true))
        val failed = SmsPartTracker(2)
        assertEquals(null, failed.record(false)); assertEquals(false, failed.record(true))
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
