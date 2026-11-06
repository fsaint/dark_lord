package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.model.AgentEvent
import com.fsaint.androidagent.model.PrincipalRole
import com.fsaint.androidagent.model.ScopedAgentSession
import com.fsaint.androidagent.policy.Principal
import com.fsaint.androidagent.policy.ScopeRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AgentRuntimeTest {
    private val scopes = ScopeRegistry()
    private val owner = scopes.sessionFor(Principal("owner", "+14155550123", PrincipalRole.OWNER), "TELEGRAM")
    private val stranger = scopes.sessionFor(Principal("unknown:+14155550999", "+14155550999", PrincipalRole.UNKNOWN), "SMS")
    private fun message(id: String, body: String = "hi", sender: String = "42") = AgentEvent(id, "telegram.received", sender, 1, mapOf("sender" to sender, "body" to body))

    @Test
    fun ownerMessageRunsOwnerTurnAndRepliesOnItsChannel() = runTest {
        val events = InMemoryEventStore()
        val replies = InMemoryReplySender()
        val runtime = AgentRuntime(events, InMemoryAuditStore(), replies) { _, event -> "echo ${event.payload["body"]}" }

        runtime.process(owner, message("t1", "ping"))

        assertEquals(listOf(SentReply("TELEGRAM", "42", "echo ping")), replies.sent)
        assertTrue("t1" in events.completed)
    }

    @Test
    fun nonOwnerSmsIsRecordedWithoutModel() = runTest {
        val events = InMemoryEventStore()
        val audit = InMemoryAuditStore()
        val replies = InMemoryReplySender()
        var turns = 0
        val runtime = AgentRuntime(events, audit, replies) { _, _ -> turns++; "should not run" }

        runtime.process(stranger, AgentEvent("s1", "sms.received", "+14155550999", 1, mapOf("sender" to "+14155550999", "body" to "who is this")))

        assertEquals(0, turns)
        assertTrue(replies.sent.isEmpty())
        assertEquals("non_owner_recorded", audit.records.single().result)
        assertTrue("s1" in events.completed)
    }

    @Test
    fun turnFailureRepliesWithReasonInsteadOfRetrying() = runTest {
        val replies = InMemoryReplySender()
        var turns = 0
        val runtime = AgentRuntime(InMemoryEventStore(), InMemoryAuditStore(), replies) { _, _ ->
            turns++; throw OpenAiProviderException(com.fsaint.androidagent.model.ToolError.NETWORK_ERROR, "HTTP 503")
        }

        runtime.process(owner, message("t2"))

        assertEquals(1, turns)
        assertEquals("The conversational model request failed (HTTP 503).", replies.sent.single().text)
    }

    @Test
    fun exhaustedOpenAiCreditsGetAPlainReply() = runTest {
        val replies = InMemoryReplySender()
        val body = """HTTP 429: { "error": { "message": "You have no credits remaining.", "type": "insufficient_quota", "code": "credit_balance_exhausted" } }"""
        val runtime = AgentRuntime(InMemoryEventStore(), InMemoryAuditStore(), replies) { _, _ ->
            throw OpenAiProviderException(com.fsaint.androidagent.model.ToolError.NETWORK_ERROR, body)
        }

        runtime.process(owner, message("q1"))

        assertEquals("OpenAI says the account is out of credits. Add billing at platform.openai.com, then try again.", replies.sent.single().text)
    }

    @Test
    fun modelRequestTimeoutGetsAPlainReply() = runTest {
        val replies = InMemoryReplySender()
        val runtime = AgentRuntime(InMemoryEventStore(), InMemoryAuditStore(), replies) { _, _ ->
            throw OpenAiProviderException(com.fsaint.androidagent.model.ToolError.NETWORK_ERROR, "SocketTimeoutException: timeout")
        }

        runtime.process(owner, message("q2"))

        assertEquals("OpenAI took too long to answer. Try again, or ask for something smaller.", replies.sent.single().text)
    }

    @Test
    fun ownerTurnsOnTheSameChannelRunInOrder() = runTest {
        val replies = InMemoryReplySender()
        val releaseSlow = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val runtime = AgentRuntime(InMemoryEventStore(), InMemoryAuditStore(), replies) { _, event ->
            val body = event.payload.getValue("body")
            started += body
            if (body == "slow") releaseSlow.await()
            body
        }

        val slow = async { runtime.process(owner, message("t4", "slow")) }
        runCurrent()
        val ping = async { runtime.process(owner, message("t5", "ping")) }
        runCurrent()
        assertEquals(listOf("slow"), started)
        releaseSlow.complete(Unit)
        slow.await(); ping.await()

        assertEquals(listOf("slow", "ping"), replies.sent.map { it.text })
    }

    @Test
    fun turnTimeoutStillRepliesOnTheChannel() = runTest {
        val events = InMemoryEventStore()
        val replies = InMemoryReplySender()
        val runtime = AgentRuntime(events, InMemoryAuditStore(), replies) { _, _ -> kotlinx.coroutines.withTimeout(10) { kotlinx.coroutines.awaitCancellation() } }

        runtime.process(owner, message("t6"))

        assertEquals("That took too long and was stopped. Try again, or ask for something smaller.", replies.sent.single().text)
        assertTrue("t6" in events.completed)
    }

    @Test
    fun transientSendFailureIsRetriedWithinOneDelivery() = runTest {
        val events = InMemoryEventStore()
        val replies = FailOnceReplySender()
        val runtime = AgentRuntime(events, InMemoryAuditStore(), replies) { _, _ -> "72%" }

        runtime.process(owner, message("t7"))

        assertEquals(listOf("72%"), replies.delivered)
        assertTrue("t7" in events.completed)
    }

    private class FailOnceReplySender : ReplySender {
        private var failed = false
        val delivered = mutableListOf<String>()
        override suspend fun send(channel: String, recipient: String, text: String) {
            if (!failed) { failed = true; throw IllegalStateException("temporary Telegram failure") }
            delivered += text
        }
    }
}
