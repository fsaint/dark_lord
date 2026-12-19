package com.fsaint.androidagent.capabilities.sms

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import com.fsaint.androidagent.model.AgentEvent
import com.fsaint.androidagent.model.ToolError
import com.fsaint.androidagent.model.ToolResult
import com.fsaint.androidagent.model.VerificationState
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

private const val SENT_REPORT_TIMEOUT_MS = 60_000L
const val MAX_SMS_REPLY_CHARS = 1_500
private const val CUT_NOTICE = "… (cut short; ask for the rest)"

/** Carriers drop very long multipart texts; the full answer stays in the chat history. */
fun boundedSmsBody(text: String): String =
    if (text.length <= MAX_SMS_REPLY_CHARS) text
    else text.take(MAX_SMS_REPLY_CHARS - CUT_NOTICE.length).dropLastWhile { it.isHighSurrogate() }.trimEnd() + CUT_NOTICE

/** Combines per-part radio reports: null until the last part, then whether every part succeeded. */
internal class SmsPartTracker(private val parts: Int) {
    private var seen = 0
    private var allOk = true
    fun record(ok: Boolean): Boolean? {
        seen++
        allOk = allOk && ok
        return if (seen == parts) allOk else null
    }
}

class SmsReplySender internal constructor(
    private val context: Context,
    private val sink: SmsEventSink,
    private val access: SmsAccess,
    private val transport: SmsTransport,
    private val provider: SmsProviderPort = ContentResolverSmsProvider(context),
) {
    constructor(context: Context, sink: SmsEventSink) : this(
        context = context,
        sink = sink,
        access = PlatformSmsAccess(context),
        transport = PlatformSmsTransport(context),
    )

    /** Sends and waits for the radio. A missing report counts as sent, so a text is never doubled. */
    suspend fun sendConfirmed(destination: String, body: String, subscriptionId: Int? = null): Boolean {
        val sent = CompletableDeferred<Boolean>()
        if (!send(destination, body, subscriptionId) { sent.complete(it) }.success) return false
        return withTimeoutOrNull(SENT_REPORT_TIMEOUT_MS) { sent.await() } ?: true
    }

    fun send(destination: String, body: String, subscriptionId: Int? = null, onSent: (Boolean) -> Unit = {}): ToolResult<String> {
        android.util.Log.i("DarkLordSms", "reply destinationLength=${destination.length} destinationSuffix=${destination.takeLast(4)}")
        if (destination.isBlank() || destination == "unknown:sms") {
            return ToolResult(
                success = false,
                error = ToolError.UNSUPPORTED,
                recoverable = false,
            )
        }
        if (!access.canSend()) {
            return ToolResult(
                success = false,
                error = ToolError.PERMISSION_REQUIRED,
                recoverable = true,
            )
        }

        val submittedAt = System.currentTimeMillis()
        val submissionId = "sms:out:${subscriptionId ?: "default"}:$submittedAt:$destination"
        val parts = try { transport.divide(body, subscriptionId) } catch (_: Exception) {
            return ToolResult(false, error = ToolError.DEVICE_BUSY, recoverable = true, verification = VerificationState.FAILED)
        }
        val resultReceivers = TransportResultReceivers(
            context = context,
            sink = sink,
            provider = provider,
            destination = destination,
            body = body,
            subscriptionId = subscriptionId,
            submissionId = submissionId,
            partCount = parts.size,
            onSent = onSent,
        )
        return try {
            resultReceivers.register()
            transport.send(
                destination = destination,
                parts = parts,
                subscriptionId = subscriptionId,
                sentIntent = resultReceivers.sentIntent,
                deliveredIntent = resultReceivers.deliveredIntent,
            )
            ToolResult(
                success = true,
                payload = submissionId,
                verification = VerificationState.UNVERIFIED,
            )
        } catch (_: SecurityException) {
            resultReceivers.unregister()
            ToolResult(false, error = ToolError.PERMISSION_REQUIRED, recoverable = true, verification = VerificationState.FAILED)
        } catch (_: Exception) {
            resultReceivers.unregister()
            ToolResult(false, error = ToolError.DEVICE_BUSY, recoverable = true, verification = VerificationState.FAILED)
        }
    }
}

internal interface SmsAccess {
    fun canSend(): Boolean
}

private class PlatformSmsAccess(private val context: Context) : SmsAccess {
    override fun canSend(): Boolean =
        context.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
}

internal interface SmsTransport {
    /** Splits text that does not fit in one SMS; a single over-long send is rejected by the radio. */
    fun divide(body: String, subscriptionId: Int?): List<String>
    /** Reports [sentIntent] and [deliveredIntent] once per part. */
    fun send(
        destination: String,
        parts: List<String>,
        subscriptionId: Int?,
        sentIntent: PendingIntent,
        deliveredIntent: PendingIntent,
    )
}

private class PlatformSmsTransport(private val context: Context) : SmsTransport {
    override fun divide(body: String, subscriptionId: Int?): List<String> = manager(subscriptionId).divideMessage(body)

    override fun send(
        destination: String,
        parts: List<String>,
        subscriptionId: Int?,
        sentIntent: PendingIntent,
        deliveredIntent: PendingIntent,
    ) {
        val manager = manager(subscriptionId)
        if (parts.size == 1) manager.sendTextMessage(destination, null, parts.single(), sentIntent, deliveredIntent)
        else manager.sendMultipartTextMessage(destination, null, ArrayList(parts),
            ArrayList(parts.map { sentIntent }), ArrayList(parts.map { deliveredIntent }))
    }

    @Suppress("DEPRECATION")
    private fun manager(subscriptionId: Int?): SmsManager {
        val selectedSubscription = subscriptionId
            ?: SmsManager.getDefaultSmsSubscriptionId().takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
            ?: context.getSystemService(SubscriptionManager::class.java)
                ?.activeSubscriptionInfoList
                ?.firstOrNull()
                ?.subscriptionId
        return selectedSubscription?.let { SmsManager.getSmsManagerForSubscriptionId(it) } ?: SmsManager.getDefault()
    }
}

private class TransportResultReceivers(
    private val context: Context,
    private val sink: SmsEventSink,
    private val provider: SmsProviderPort,
    private val destination: String,
    private val body: String,
    private val subscriptionId: Int?,
    private val submissionId: String,
    partCount: Int,
    private val onSent: (Boolean) -> Unit,
) {
    private val sentParts = SmsPartTracker(partCount)
    private val deliveredParts = SmsPartTracker(partCount)
    private val token = requestCode.incrementAndGet()
    private val sentAction = "${context.packageName}.SMS_SENT.$token"
    private val deliveredAction = "${context.packageName}.SMS_DELIVERED.$token"
    private var sentRegistered = false
    private var deliveredRegistered = false

    private val sentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            android.util.Log.i("DarkLordSms", "reply sent resultCode=$resultCode")
            val allSent = sentParts.record(resultCode == Activity.RESULT_OK) ?: return
            // Android records texts sent by other apps itself; only the default app has to do it.
            if (holdsSmsRole(context)) persistSentResult(provider, allSent, destination, body, System.currentTimeMillis(), subscriptionId)
            publish("sms.sent", if (allSent) VerificationState.UNVERIFIED else VerificationState.FAILED, resultCode)
            unregisterSent()
            if (!allSent) unregisterDelivered()
            onSent(allSent)
        }
    }

    private val deliveredReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val allDelivered = deliveredParts.record(resultCode == Activity.RESULT_OK) ?: return
            publish("sms.delivered", if (allDelivered) VerificationState.VERIFIED else VerificationState.FAILED, resultCode)
            unregisterDelivered()
        }
    }

    val sentIntent: PendingIntent = pendingBroadcast(sentAction, token)
    val deliveredIntent: PendingIntent = pendingBroadcast(deliveredAction, token + 1)

    fun register() {
        ContextCompat.registerReceiver(context, sentReceiver, IntentFilter(sentAction), ContextCompat.RECEIVER_NOT_EXPORTED)
        sentRegistered = true
        ContextCompat.registerReceiver(context, deliveredReceiver, IntentFilter(deliveredAction), ContextCompat.RECEIVER_NOT_EXPORTED)
        deliveredRegistered = true
    }

    fun unregister() {
        unregisterSent()
        unregisterDelivered()
    }

    private fun pendingBroadcast(action: String, requestCode: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        requestCode,
        Intent(action).setPackage(context.packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun publish(type: String, verification: VerificationState, resultCode: Int) {
        val occurredAt = System.currentTimeMillis()
        sink.publish(
            AgentEvent(
                id = "$submissionId:$type:$occurredAt",
                type = type,
                source = destination,
                occurredAtEpochMs = occurredAt,
                payload = mapOf(
                    "destination" to destination,
                    "body" to body,
                    "subscriptionId" to (subscriptionId?.toString() ?: ""),
                    "resultCode" to resultCode.toString(),
                    "verification" to verification.name,
                ),
            ),
        )
    }

    private fun unregisterSent() {
        if (sentRegistered) {
            context.unregisterReceiver(sentReceiver)
            sentRegistered = false
        }
    }

    private fun unregisterDelivered() {
        if (deliveredRegistered) {
            context.unregisterReceiver(deliveredReceiver)
            deliveredRegistered = false
        }
    }

    private companion object {
        val requestCode = AtomicInteger(10_000)
    }
}
