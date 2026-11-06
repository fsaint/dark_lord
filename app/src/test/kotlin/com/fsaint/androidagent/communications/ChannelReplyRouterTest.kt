package com.fsaint.androidagent.communications

import com.fsaint.androidagent.runtime.ReplySender
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChannelReplyRouterTest {
    private class Recording : ReplySender {
        val sent = mutableListOf<Triple<String, String, String>>()
        override suspend fun send(channel: String, recipient: String, text: String) { sent += Triple(channel, recipient, text) }
    }

    private val voice = Recording()
    private val telegram = Recording()
    private val sms = Recording()
    private val logs = mutableListOf<String>()
    private val router = ChannelReplyRouter(voice = voice, telegram = telegram, sms = sms, log = { logs += it })

    @Test
    fun eachConversationalChannelReachesItsOwnTransport() = runTest {
        router.send("VOICE", "owner", "v")
        router.send("TELEGRAM", "42", "t")
        router.send("SMS", "+14155550100", "s")

        assertEquals(listOf(Triple("VOICE", "owner", "v")), voice.sent)
        assertEquals(listOf(Triple("TELEGRAM", "42", "t")), telegram.sent)
        assertEquals(listOf(Triple("SMS", "+14155550100", "s")), sms.sent)
    }

    @Test
    fun unknownChannelReplyIsDropped() = runTest {
        router.send("NOTIFICATION", "com.example.mail", "notification reply")
        router.send("CALL", "+14155550100", "call reply")
        router.send("LOCAL_API", "local-api", "api reply")

        assertTrue(sms.sent.isEmpty())
        assertTrue(telegram.sent.isEmpty())
        assertTrue(voice.sent.isEmpty())
        assertEquals(3, logs.size)
    }

    @Test
    fun blankSmsDestinationIsNotSent() = runTest {
        router.send("SMS", "", "reply")

        assertTrue(sms.sent.isEmpty())
    }
}
