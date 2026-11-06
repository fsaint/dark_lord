package com.fsaint.androidagent.communications

import com.fsaint.androidagent.model.AgentEvent
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class EventRoutingTest {
    private fun event(type: String, body: String? = null) =
        AgentEvent("id", type, "+14155550100", 0, buildMap { body?.let { put("body", it) } })

    @Test
    fun notificationEventIsRecordedWithoutModelOrReply() =
        assertEquals(EventRoute.RECORD_ONLY, routeEvent("NOTIFICATION", event("notification.posted")))

    @Test
    fun callStateEventIsRecordOnly() =
        assertEquals(EventRoute.RECORD_ONLY, routeEvent("CALL", event("call.state")))

    @Test
    fun smsReceivedIsConversation() =
        assertEquals(EventRoute.CONVERSATION, routeEvent("SMS", event("sms.received", "what's the weather")))

    @Test
    fun adminSmsIsOwnerCommand() =
        assertEquals(EventRoute.OWNER_COMMAND, routeEvent("SMS", event("sms.received", " status ")))

    @Test
    fun smsSentAndDeliveredAreTransportEvidence() {
        assertEquals(EventRoute.SMS_TRANSPORT, routeEvent("SMS", event("sms.sent")))
        assertEquals(EventRoute.SMS_TRANSPORT, routeEvent("SMS", event("sms.delivered")))
    }

    @Test
    fun telegramIsConversation() =
        assertEquals(EventRoute.CONVERSATION, routeEvent("TELEGRAM", event("telegram.received", "hi")))
}
