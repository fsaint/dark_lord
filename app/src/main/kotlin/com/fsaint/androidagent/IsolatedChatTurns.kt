package com.fsaint.androidagent

import com.fsaint.androidagent.runtime.ConversationResult
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Runs each request in its own new chat and archives it afterwards, so independent requests (the
 * local test API) never share history or block each other on a busy chat.
 */
class IsolatedChatTurns(
    private val create: suspend () -> String,
    private val run: suspend (chatId: String, text: String) -> ConversationResult,
    private val archive: suspend (chatId: String) -> Unit,
) {
    suspend fun run(text: String): ConversationResult {
        val chatId = create()
        try {
            return run(chatId, text)
        } finally {
            withContext(NonCancellable) { runCatching { archive(chatId) } }
        }
    }
}
