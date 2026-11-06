package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.model.AgentEvent
import com.fsaint.androidagent.model.AuditRecord
import com.fsaint.androidagent.model.AuthorizationDecision
import com.fsaint.androidagent.model.PrincipalRole
import com.fsaint.androidagent.model.ScopedAgentSession
import com.fsaint.androidagent.model.ToolError
import com.fsaint.androidagent.model.VerificationState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Handles inbound messages on remote channels (SMS, Telegram). Only the owner gets a model turn,
 * run by [ownerTurn] in that channel's persistent chat; everyone else is recorded only.
 * Owner turns on one channel run in arrival order, because a chat holds one request at a time.
 */
class AgentRuntime(
    private val events: EventStore,
    private val audit: AuditStore,
    private val replies: ReplySender,
    private val ownerTurn: suspend (ScopedAgentSession, AgentEvent) -> String,
) {
    private val turnLocks = ConcurrentHashMap<String, Mutex>()

    suspend fun process(session: ScopedAgentSession, event: AgentEvent) {
        events.enqueue(event)
        events.pendingReply(event.id)?.let { pending ->
            replies.send(pending.channel, pending.recipient, pending.text)
            events.clearPendingReply(event.id)
            events.markCompleted(event.id)
            return
        }
        if (session.role != PrincipalRole.OWNER) {
            audit.append(AuditRecord("${event.id}:recorded", event.occurredAtEpochMs, event.id, session.principalId, session.scopeId, session.id,
                tool = event.type, authorization = AuthorizationDecision.DENY, verification = VerificationState.UNVERIFIED, result = "non_owner_recorded"))
            events.markCompleted(event.id)
            return
        }
        val recipient = event.payload["sender"]?.takeIf(String::isNotBlank) ?: event.source
        val text = turnLocks.getOrPut(session.id) { Mutex() }.withLock {
            try {
                ownerTurn(session, event)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failureMessage(error)
            }
        }
        events.savePendingReply(PendingReply(event.id, session.channel, recipient, text))
        replies.send(session.channel, recipient, text)
        events.clearPendingReply(event.id)
        events.markCompleted(event.id)
    }

    private fun failureMessage(error: Exception): String {
        val provider = error as? OpenAiProviderException
        val detail = provider?.detail?.let { " ($it)" }.orEmpty()
        return when {
            provider?.detail?.startsWith("model ") == true -> "The configured model is unavailable$detail. Change the model in Settings."
            provider?.error == ToolError.PERMISSION_REQUIRED -> "The owner API key was rejected by OpenAI$detail."
            provider?.error == ToolError.NETWORK_ERROR -> "The conversational model request failed$detail."
            provider?.error == ToolError.NOT_FOUND -> "The conversational model returned an unreadable response."
            else -> "I couldn't finish that request (${error.diagnosticMessage()})."
        }
    }

    private fun Throwable.diagnosticMessage(): String = generateSequence(this) { it.cause }
        .take(3)
        .joinToString(" <- ") { error ->
            val detail = error.message.orEmpty().replace(Regex("[\\r\\n\\t]+"), " ").take(240)
            error::class.simpleName.orEmpty() + if (detail.isBlank()) "" else ": $detail"
        }
}
