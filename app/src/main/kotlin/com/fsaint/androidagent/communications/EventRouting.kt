package com.fsaint.androidagent.communications

import com.fsaint.androidagent.model.AgentEvent

enum class EventRoute { OWNER_COMMAND, SMS_TRANSPORT, RECORD_ONLY, CONVERSATION }

/** Decides what an inbound event may trigger. Only conversational channels reach the model. */
internal fun routeEvent(channel: String, event: AgentEvent): EventRoute = when (channel.uppercase()) {
    "SMS" -> when {
        event.type == "sms.received" && event.payload["body"].isAdministrativeCommand() -> EventRoute.OWNER_COMMAND
        event.type in SMS_TRANSPORT_EVENTS -> EventRoute.SMS_TRANSPORT
        else -> EventRoute.CONVERSATION
    }
    "TELEGRAM", "VOICE" -> EventRoute.CONVERSATION
    else -> EventRoute.RECORD_ONLY
}

private val SMS_TRANSPORT_EVENTS = setOf("sms.sent", "sms.delivered")

internal fun String?.isAdministrativeCommand(): Boolean = this?.trim()?.let { command ->
    command.equals("STATUS", ignoreCase = true) ||
        command.startsWith("KNOWN ", ignoreCase = true) ||
        command.startsWith("APPROVE ", ignoreCase = true) ||
        command.startsWith("REJECT ", ignoreCase = true)
} == true
