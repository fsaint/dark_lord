package com.fsaint.androidagent

import com.fsaint.androidagent.runtime.ConversationResult
import com.fsaint.androidagent.runtime.ConversationStopReason
import com.fsaint.androidagent.runtime.ConversationTranscript
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class IsolatedChatTurnsTest {
    @Test fun concurrentRequestsUseSeparateChatsThatAreArchivedAfterwards() = runTest {
        var next = 0
        val used = mutableListOf<String>()
        val archived = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        val turns = IsolatedChatTurns(
            create = { "chat-${next++}" },
            run = { chatId, text -> used += chatId; release.await(); ConversationResult(text, ConversationTranscript(), 1, emptyList(), ConversationStopReason.FINAL_RESPONSE) },
            archive = { archived += it },
        )

        val first = async { turns.run("a") }
        val second = async { turns.run("b") }
        runCurrent()
        release.complete(Unit)

        assertEquals(listOf("a", "b"), listOf(first.await().response, second.await().response))
        assertEquals(listOf("chat-0", "chat-1"), used)
        assertEquals(setOf("chat-0", "chat-1"), archived.toSet())
    }

    @Test fun failedRequestStillArchivesItsChat() = runTest {
        val archived = mutableListOf<String>()
        val turns = IsolatedChatTurns(create = { "chat-x" }, run = { _, _ -> error("model down") }, archive = { archived += it })

        assertFailsWith<IllegalStateException> { turns.run("a") }
        assertEquals(listOf("chat-x"), archived)
    }
}
