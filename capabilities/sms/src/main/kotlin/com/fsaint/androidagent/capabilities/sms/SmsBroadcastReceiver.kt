package com.fsaint.androidagent.capabilities.sms

import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import android.telephony.SubscriptionManager
import com.fsaint.androidagent.model.AgentEvent

interface SmsEventSink {
    fun publish(event: AgentEvent)
}

/** Process-wide application wiring used when Android creates the manifest receiver. */
object SmsBroadcastReceiverDependencies {
    @Volatile
    private var eventSink: SmsEventSink = NoOpSmsEventSink

    fun configure(eventSink: SmsEventSink) {
        this.eventSink = eventSink
    }

    internal fun sink(): SmsEventSink = eventSink
}

class SmsBroadcastReceiver(
    private val sink: SmsEventSink = SmsBroadcastReceiverDependencies.sink(),
    private val provider: (Context) -> SmsProviderPort = ::ContentResolverSmsProvider,
    private val isDefaultSmsApp: (Context) -> Boolean = ::holdsSmsRole,
) : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (!shouldHandleInbound(action, isDefaultSmsApp(context))) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent).map { message ->
            val sender = message?.originatingAddress.orEmpty()
            Log.i("DarkLordSms", "received action=${action.substringAfterLast('.')} senderLength=${sender.length} senderSuffix=${sender.takeLast(4)}")
            InboundSms(sender, message?.messageBody.orEmpty(), message?.timestampMillis ?: 0L)
        }
        // Storing the text is disk work. goAsync also keeps the phone awake until it is stored.
        val pending: PendingResult? = goAsync()
        val store = {
            try {
                persistAndPublish(action, messages, intent.subscriptionIdOrNull(), provider(context), sink)
            } catch (error: Exception) {
                Log.e("DarkLordSms", "could not hand text to the agent: ${error::class.simpleName}")
            } finally {
                pending?.finish()
            }
        }
        if (pending == null) store() else Thread({ store() }, "sms-inbound").start()
    }
}

internal fun Intent.subscriptionIdOrNull(): Int? =
    getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }

internal fun inboundEventId(subscriptionId: Int?, timestamp: Long, source: String, body: String): String =
    "sms:${subscriptionId ?: "default"}:$timestamp:$source:${body.hashCode().toUInt().toString(16)}"

private object NoOpSmsEventSink : SmsEventSink {
    override fun publish(event: AgentEvent) = Unit
}

/** The default SMS app gets both broadcasts for one text; every other app gets only SMS_RECEIVED. */
internal fun shouldHandleInbound(action: String, isDefaultSmsApp: Boolean): Boolean = when (action) {
    Telephony.Sms.Intents.SMS_DELIVER_ACTION -> true
    Telephony.Sms.Intents.SMS_RECEIVED_ACTION -> !isDefaultSmsApp
    else -> false
}

internal fun holdsSmsRole(context: Context): Boolean =
    context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_SMS) == true

internal const val UNKNOWN_SMS_SOURCE = "unknown:sms"
