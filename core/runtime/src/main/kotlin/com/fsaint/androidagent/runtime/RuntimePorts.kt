package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.model.AgentEvent
import com.fsaint.androidagent.model.AuditRecord
import com.fsaint.androidagent.model.ScopedAgentSession
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.policy.AgentContext

/**
 * Durable event state and its reply outbox.  A reply is stored before transport delivery so a
 * transient channel failure can retry delivery without re-running the agent or its tools.
 */
interface EventStore {
    suspend fun enqueue(event: AgentEvent)
    suspend fun pendingReply(eventId: String): PendingReply? = null
    suspend fun savePendingReply(reply: PendingReply) = Unit
    suspend fun clearPendingReply(eventId: String) = Unit
    /** Reserves an external tool effect before the tool is allowed to mutate device state. */
    suspend fun reserveToolEffect(eventId: String, tool: ToolCall, turn: Int = 0): ToolEffectReservation = ToolEffectReservation.Reserved
    suspend fun completeToolEffect(eventId: String, tool: ToolCall, turn: Int = 0, result: com.fsaint.androidagent.model.ToolResult<Any>) = Unit
    suspend fun markCompleted(eventId: String)
}
interface AuditStore { suspend fun append(record: AuditRecord) }
interface ReplySender { suspend fun send(channel: String, recipient: String, text: String) }

/** Bounded Telegram messaging boundary used by the Android polling channel and reply sender. */
interface TelegramMessagingClient {
    suspend fun sendMessage(chatId: String, text: String): TelegramResult
    suspend fun getUpdates(offset: Long?, timeoutSeconds: Int): List<TelegramUpdate>
}

/** A failed Bot API send must reach the runtime so the inbound event stays retryable. */
class TelegramReplyException(errorCode: Int?) : IllegalStateException(
    "Telegram reply delivery failed${errorCode?.let { " (HTTP $it)" }.orEmpty()}",
)

/** The bot could not check for messages; without this, an outage looks like an empty inbox. */
class TelegramPollException(val errorCode: Int?, description: String) : IllegalStateException(
    "Telegram polling failed${errorCode?.let { " (HTTP $it)" }.orEmpty()}: ${description.take(200)}",
)

/** Splits at the last line break or space before Telegram's limit; never inside a character. */
internal fun splitTelegramText(text: String, limit: Int = 4_096): List<String> {
    val pieces = mutableListOf<String>()
    var rest = text
    while (rest.length > limit) {
        val window = rest.substring(0, limit + 1)
        val newline = window.lastIndexOf('\n')
        val space = window.lastIndexOf(' ')
        val boundary = if (newline > limit / 2) newline else space
        if (boundary > limit / 2) {
            pieces += rest.substring(0, boundary)
            rest = rest.substring(boundary + 1)
        } else {
            val cut = if (rest[limit - 1].isHighSurrogate()) limit - 1 else limit
            pieces += rest.substring(0, cut)
            rest = rest.substring(cut)
        }
    }
    return (pieces + rest).filter(String::isNotBlank)
}

/** Routes only Telegram replies to the originating Telegram chat. */
class TelegramReplySender(
    private val client: TelegramMessagingClient,
) : ReplySender {
    override suspend fun send(channel: String, recipient: String, text: String) {
        if (channel.equals(TELEGRAM_CHANNEL, ignoreCase = true) && recipient.isNotBlank() && text.isNotBlank()) {
            for (piece in splitTelegramText(text)) {
                when (val result = client.sendMessage(recipient, piece)) {
                    is TelegramResult.Success -> Unit
                    is TelegramResult.Failure -> throw TelegramReplyException(result.errorCode)
                }
            }
        }
    }

    private companion object {
        const val TELEGRAM_CHANNEL = "TELEGRAM"
    }
}
interface EscalationStore { suspend fun save(escalation: Escalation); suspend fun resolve(id: String, decision: OwnerDecision): Escalation? }

data class Escalation(val id: String, val sessionId: String, val channel: String, val recipient: String, val question: String, val reason: String, val proposedAction: String)
enum class OwnerDecision { Approve, Reject }
data class SentReply(val channel: String, val recipient: String, val text: String)
data class PendingReply(val eventId: String, val channel: String, val recipient: String, val text: String)
sealed interface ToolEffectReservation {
    data object Reserved : ToolEffectReservation
    data object Pending : ToolEffectReservation
    data class Completed(val result: com.fsaint.androidagent.model.ToolResult<Any>) : ToolEffectReservation
}
