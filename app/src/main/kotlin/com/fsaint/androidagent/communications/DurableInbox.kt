package com.fsaint.androidagent.communications

import com.fsaint.androidagent.model.AgentEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** The persistent queue behind [DurableInbox]; the database row is the only copy that matters. */
interface InboxStore {
    suspend fun enqueue(event: AgentEvent)
    /** Unanswered messages of one type, oldest arrival first. */
    suspend fun pending(type: String): List<AgentEvent>
    suspend fun complete(eventId: String)
}

interface KeepAwake {
    /** Covers the short gap between accepting a message and a worker picking it up. */
    fun nudge()
    suspend fun <T> during(block: suspend () -> T): T

    object None : KeepAwake {
        override fun nudge() = Unit
        override suspend fun <T> during(block: suspend () -> T): T = block()
    }
}

/**
 * Every inbound text and Telegram message is stored before anything else happens, and stays stored
 * until it has been answered. Nothing is lost when the runtime is stopped, the process dies or a
 * reply cannot be sent: the next [drain] picks it up. Each channel is answered in arrival order.
 */
class DurableInbox(
    private val store: InboxStore,
    private val keepAwake: KeepAwake,
    private val dispatch: suspend (AgentEvent, String) -> Unit,
    private val prepare: suspend () -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = { android.util.Log.w("DarkLordInbox", it) },
) {
    private data class Failure(val attempts: Int, val retryAt: Long)

    private val channelLocks = CHANNEL_TYPES.keys.associateWith { Mutex() }
    private val failures = ConcurrentHashMap<String, Failure>()
    private val prepareLock = Mutex()
    @Volatile private var prepared = false

    /** Returns once the message is safely stored. The caller may then acknowledge it. */
    suspend fun accept(event: AgentEvent) {
        require(channelOf(event) != null) { "Not an inbox message: ${event.type}" }
        ensurePrepared()
        store.enqueue(event)
        keepAwake.nudge()
    }

    /** Answers every message that is due on [channel]. Safe to call from anywhere, at any time. */
    suspend fun drain(channel: String) {
        val type = CHANNEL_TYPES.getValue(channel)
        ensurePrepared()
        channelLocks.getValue(channel).withLock {
            while (true) {
                val now = clock()
                val event = store.pending(type).firstOrNull { (failures[it.id]?.retryAt ?: 0L) <= now } ?: return
                if (now - event.occurredAtEpochMs > MAX_AGE_MS) {
                    log("expired channel=$channel event=${event.id}")
                    store.complete(event.id)
                    failures.remove(event.id)
                    continue
                }
                try {
                    keepAwake.during { dispatch(event, channel) }
                    store.complete(event.id)
                    failures.remove(event.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled // Still pending: the next start answers it.
                } catch (error: Exception) {
                    val attempts = (failures[event.id]?.attempts ?: 0) + 1
                    if (attempts >= MAX_ATTEMPTS) {
                        // Never reachable (bad number, blocked bot): stop resending. The answer is in the chat.
                        log("gave up after $attempts attempts channel=$channel event=${event.id}")
                        store.complete(event.id)
                        failures.remove(event.id)
                        continue
                    }
                    val wait = RETRY_DELAYS_MS[(attempts - 1).coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
                    failures[event.id] = Failure(attempts, clock() + wait)
                    log("attempt $attempts failed channel=$channel event=${event.id}: ${error::class.simpleName}; retry in ${wait / 1000}s")
                }
            }
        }
    }

    private suspend fun ensurePrepared() {
        if (prepared) return
        prepareLock.withLock {
            if (prepared) return
            prepare()
            prepared = true
        }
    }

    companion object {
        private val CHANNEL_TYPES = mapOf("SMS" to "sms.received", "TELEGRAM" to "telegram.received")
        private val RETRY_DELAYS_MS = listOf(60_000L, 5 * 60_000L, 15 * 60_000L, 60 * 60_000L)
        private const val MAX_ATTEMPTS = 8
        private const val MAX_AGE_MS = 7 * 86_400_000L
        val channels: Set<String> get() = CHANNEL_TYPES.keys
        fun channelOf(event: AgentEvent): String? = CHANNEL_TYPES.entries.firstOrNull { it.value == event.type }?.key
    }
}
