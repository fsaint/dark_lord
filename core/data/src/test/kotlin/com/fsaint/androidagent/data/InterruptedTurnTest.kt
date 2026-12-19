package com.fsaint.androidagent.data

import androidx.test.core.app.ApplicationProvider
import com.fsaint.androidagent.model.*
import com.fsaint.androidagent.policy.*
import com.fsaint.androidagent.runtime.*
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.*

/** A message whose turn was cut off by a restart is presented again with the same request id. */
@RunWith(RobolectricTestRunner::class)
class InterruptedTurnTest {
    private fun event(id: String) = AgentEvent(id, "telegram.received", "42", 1, mapOf("body" to "Question"))
    private fun request(id: String): ConversationRequest {
        val scopes = ScopeRegistry()
        val session = scopes.sessionFor(Principal("owner", "+14155550123", PrincipalRole.OWNER), "TELEGRAM")
        return ConversationRequest(session, event(id), ScopedContextBuilder(scopes, emptyMap(), emptySet(), emptySet()).build(session), "Question")
    }

    private suspend fun interrupted(db: AgentDatabase, toolCall: ToolCall?): Pair<ConversationResult, Int> {
        val store = ChatRepository(db)
        val chat = store.channelChat("owner", "TELEGRAM")
        assertTrue(store.begin("owner", chat.id, "t1", "Question", "TELEGRAM"))
        toolCall?.let { EventRepository(db.eventDao()).reserveToolEffect("t1", it, 0) }
        store.recover()
        var runs = 0
        val turns = ChatTurnCoordinator(store, { null }, {}, {}, {
            runs++
            ConversationResult("Answer", ConversationTranscript(), 1, emptyList(), ConversationStopReason.FINAL_RESPONSE)
        })
        val result = turns.run(request("t1"), chat.id)
        if (runs > 0) {
            assertEquals(listOf("user" to "Question", "assistant" to "Answer"), store.messages("owner", chat.id).map { it.role to it.text })
            assertEquals("COMPLETE", store.request("owner", "t1")?.state)
        }
        return result to runs
    }

    @Test fun questionInterruptedBeforeAnyActionIsAnswered() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try { assertEquals("Answer" to 1, interrupted(db, null).let { it.first.response to it.second }) } finally { db.close() }
    }

    @Test fun questionInterruptedDuringAReadOnlyLookupIsAnswered() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try { assertEquals(1, interrupted(db, ToolCall("device.battery", emptyMap())).second) } finally { db.close() }
    }

    @Test fun interruptedSideEffectIsNeverRepeated() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val (result, runs) = interrupted(db, ToolCall("sms.reply", mapOf("number" to "+1", "message" to "hi")))
            assertEquals(0, runs)
            assertTrue("did not repeat" in result.response.orEmpty())
        } finally { db.close() }
    }

    @Test fun pendingMessagesAreReturnedInArrivalOrderForOneType() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val events = EventRepository(db.eventDao())
            listOf("telegram:9", "telegram:10", "telegram:11").forEach { events.enqueue(event(it)) }
            events.enqueue(event("sms:1").copy(type = "sms.received"))
            events.markCompleted("telegram:9")
            assertEquals(listOf("telegram:10", "telegram:11"), events.pending("telegram.received").map { it.id })
        } finally { db.close() }
    }
}
