package com.fsaint.androidagent.communications

import com.fsaint.androidagent.runtime.ReplySender

/**
 * Sends a reply only on the channel the conversation arrived on. Channels that are not
 * conversations (notifications, call state, anything unknown) never fall back to SMS.
 */
class ChannelReplyRouter(
    private val voice: ReplySender,
    private val telegram: ReplySender,
    private val sms: ReplySender,
    private val log: (String) -> Unit = { android.util.Log.w("DarkLordReply", it) },
) : ReplySender {
    override suspend fun send(channel: String, recipient: String, text: String) {
        when (channel.uppercase()) {
            "VOICE" -> voice.send(channel, recipient, text)
            "TELEGRAM" -> telegram.send(channel, recipient, text)
            "SMS" -> if (recipient.isNotBlank()) sms.send(channel, recipient, text) else log("dropped SMS reply with blank recipient")
            else -> log("dropped reply for non-conversational channel=$channel")
        }
    }
}
