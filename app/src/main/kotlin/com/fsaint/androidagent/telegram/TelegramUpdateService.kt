package com.fsaint.androidagent.telegram

import android.content.Context
import com.fsaint.androidagent.model.AgentEvent
import com.fsaint.androidagent.model.DeliveryState
import com.fsaint.androidagent.runtime.TelegramMessagingClient
import com.fsaint.androidagent.runtime.TelegramPollException
import com.fsaint.androidagent.ui.TelegramLink
import com.fsaint.androidagent.ui.telegramProblem
import com.fsaint.androidagent.runtime.TelegramUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.LinkedHashSet

/** The durable acknowledgement boundary for an inbound Telegram update. */
fun interface TelegramInboundEventSink {
    suspend fun accept(event: AgentEvent, channel: String)
}

/**
 * Makes inbound acceptance safe after a crash between durable event insertion and offset commit.
 * A known event has already crossed the durable boundary, so it is acknowledged without invoking
 * the agent a second time.
 */
class IdempotentTelegramInboundEventSink(
    private val eventState: suspend (eventId: String) -> DeliveryState?,
    private val delegate: TelegramInboundEventSink,
) : TelegramInboundEventSink {
    override suspend fun accept(event: AgentEvent, channel: String) {
        if (eventState(event.id) != DeliveryState.COMPLETED) delegate.accept(event, channel)
    }
}

/** Persists the next Telegram update offset after successful durable event acceptance. */
interface TelegramUpdateCheckpointStore {
    suspend fun loadOffset(): Long?
    suspend fun saveOffset(offset: Long)
}

/** App-owned durable offset store. `commit()` makes acknowledgement survive process death. */
class SharedPreferencesTelegramUpdateCheckpointStore(context: Context) : TelegramUpdateCheckpointStore {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override suspend fun loadOffset(): Long? = preferences
        .takeIf { it.contains(OFFSET_KEY) }
        ?.getLong(OFFSET_KEY, 0L)

    override suspend fun saveOffset(offset: Long) {
        check(preferences.edit().putLong(OFFSET_KEY, offset).commit()) { "Could not persist Telegram update offset" }
    }

    private companion object {
        const val PREFERENCES_NAME = "telegram_update_checkpoint"
        const val OFFSET_KEY = "next_offset"
    }
}

/**
 * Owns the cancellable bot long-poll loop. A Telegram update is acknowledged only after the
 * inbound sink returns successfully and the resulting next offset is durably persisted.
 */
class TelegramUpdateService(
    private val client: TelegramMessagingClient,
    private val scope: CoroutineScope,
    private val eventSink: TelegramInboundEventSink,
    private val checkpointStore: TelegramUpdateCheckpointStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pollTimeoutSeconds: Int = DEFAULT_POLL_TIMEOUT_SECONDS,
    private val log: (String) -> Unit = { android.util.Log.w("DarkLordTelegram", it) },
) {
    private val lifecycleLock = Any()
    private val pollLock = Mutex()
    private val stateLock = Mutex()
    private val deliveredUpdateIds = LinkedHashSet<Long>()
    private val reservedUpdateIds = mutableSetOf<Long>()
    private var restored = false
    private var nextOffset: Long? = null

    @Volatile
    private var pollJob: Job? = null

    val isRunning: Boolean get() = pollJob?.isActive == true

    private val currentLink = MutableStateFlow<TelegramLink>(TelegramLink.Unknown)
    /** What the last poll showed, for the settings screen. */
    val link = currentLink.asStateFlow()

    /** Starts at most one polling loop and immediately returns without blocking application startup. */
    fun start(): Job = synchronized(lifecycleLock) {
        pollJob?.takeIf(Job::isActive) ?: scope.launch {
            var lastProblem: String? = null
            while (isActive) {
                try {
                    val received = pollOnce()
                    if (lastProblem != null) log("poll recovered")
                    lastProblem = null
                    currentLink.value = TelegramLink.Connected
                    if (!received) delay(EMPTY_POLL_BACKOFF_MILLIS)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // The client redacts transport failures. Back off before retrying the same offset.
                    val problem = error.message?.take(240) ?: error::class.simpleName.orEmpty()
                    if (problem != lastProblem) log("poll failed: $problem")
                    lastProblem = problem
                    currentLink.value = TelegramLink.Problem(telegramProblem((error as? TelegramPollException)?.errorCode))
                    delay(FAILURE_BACKOFF_MILLIS)
                }
            }
        }.also { pollJob = it }
    }

    /** Performs one bounded poll; public for deterministic lifecycle integration tests. */
    suspend fun pollOnce(): Boolean = pollLock.withLock {
        val requestedOffset = currentOffset()
        val updates = client.getUpdates(requestedOffset, pollTimeoutSeconds.coerceIn(0, MAX_POLL_TIMEOUT_SECONDS))
            .sortedBy(TelegramUpdate::updateId)
        if (updates.isEmpty()) return false
        updates.forEach { update -> accept(update) }
        return true
    }

    private suspend fun accept(update: TelegramUpdate) {
        val acknowledgedOffset = update.updateId.nextOffset()
        val reserved = stateLock.withLock {
            restoreOffsetLocked()
            if (nextOffset?.let { acknowledgedOffset <= it } == true || update.updateId in deliveredUpdateIds || update.updateId in reservedUpdateIds) {
                false
            } else {
                reservedUpdateIds += update.updateId
                true
            }
        }
        if (!reserved) return
        try {
            val chatId = update.chatId
            val text = update.text
            if (chatId != null && text != null) {
                eventSink.accept(
                    AgentEvent(
                        id = "telegram:${update.updateId}",
                        type = "telegram.received",
                        source = chatId,
                        occurredAtEpochMs = clock(),
                        payload = mapOf("sender" to chatId, "body" to text),
                    ),
                    TELEGRAM_CHANNEL,
                )
            }
            checkpointStore.saveOffset(acknowledgedOffset)
            stateLock.withLock {
                nextOffset = maxOf(nextOffset ?: Long.MIN_VALUE, acknowledgedOffset)
                rememberDeliveredLocked(update.updateId)
                reservedUpdateIds.remove(update.updateId)
            }
        } catch (error: Throwable) {
            stateLock.withLock { reservedUpdateIds.remove(update.updateId) }
            throw error
        }
    }

    private suspend fun currentOffset(): Long? = stateLock.withLock {
        restoreOffsetLocked()
        nextOffset
    }

    /** Cancels the managed loop and waits for every active poll to leave the durable boundary. */
    suspend fun stop() {
        val job = synchronized(lifecycleLock) {
            pollJob.also { pollJob = null }
        }
        job?.cancelAndJoin()
        pollLock.withLock { }
    }

    private suspend fun restoreOffsetLocked() {
        if (!restored) {
            nextOffset = checkpointStore.loadOffset()
            restored = true
        }
    }

    private fun rememberDeliveredLocked(updateId: Long) {
        deliveredUpdateIds += updateId
        while (deliveredUpdateIds.size > MAX_REMEMBERED_UPDATES) {
            deliveredUpdateIds.remove(deliveredUpdateIds.first())
        }
    }

    private fun Long.nextOffset(): Long {
        require(this >= 0L && this < Long.MAX_VALUE) { "Invalid Telegram update id" }
        return this + 1L
    }

    private companion object {
        const val TELEGRAM_CHANNEL = "TELEGRAM"
        const val DEFAULT_POLL_TIMEOUT_SECONDS = 30
        const val MAX_POLL_TIMEOUT_SECONDS = 50
        const val EMPTY_POLL_BACKOFF_MILLIS = 1_000L
        const val FAILURE_BACKOFF_MILLIS = 5_000L
        const val MAX_REMEMBERED_UPDATES = 1_024
    }
}
