package com.fsaint.androidagent.telegram

import com.fsaint.androidagent.model.AgentEvent
import kotlinx.coroutines.CancellationException

/**
 * Accepts a Telegram update by recording it durably, then runs its agent turn in the background so
 * the poll loop never waits on the model. A failed turn is logged and replied to by the runtime;
 * it is never redelivered, so one bad message cannot block the updates behind it.
 */
class DurableAsyncTelegramSink(
    private val record: suspend (AgentEvent) -> Unit,
    private val launch: (suspend () -> Unit) -> Unit,
    private val dispatch: suspend (AgentEvent, String) -> Unit,
    private val log: (String) -> Unit = { android.util.Log.w("DarkLordTelegram", it) },
) : TelegramInboundEventSink {
    override suspend fun accept(event: AgentEvent, channel: String) {
        record(event)
        launch {
            try {
                dispatch(event, channel)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log("turn failed event=${event.id}: ${error::class.simpleName}")
            }
        }
    }
}
