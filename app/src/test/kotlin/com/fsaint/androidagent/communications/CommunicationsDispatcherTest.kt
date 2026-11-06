package com.fsaint.androidagent.communications

import com.fsaint.androidagent.model.AgentEvent
import com.fsaint.androidagent.model.PrincipalRole
import com.fsaint.androidagent.model.ScopedAgentSession
import com.fsaint.androidagent.policy.Principal
import com.fsaint.androidagent.policy.PrincipalDirectory
import com.fsaint.androidagent.policy.ScopeRegistry
import com.fsaint.androidagent.runtime.AgentRuntime
import com.fsaint.androidagent.runtime.AuditStore
import com.fsaint.androidagent.runtime.EventStore
import com.fsaint.androidagent.runtime.ReplySender
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class CommunicationsDispatcherTest {
    @Test
    fun unknownSmsDispatchesAnUnknownScopedSession() = runTest {
        val planner = RecordingPlanner()
        val scopes = ScopeRegistry()
        val runtime = AgentRuntime(NoOpEventStore, planner, NoOpReplySender) { _, _ -> "" }
        val dispatcher = CommunicationsDispatcher(EmptyPrincipalDirectory, scopes, runtime) { source -> source }
        val event = AgentEvent("1", "sms.received", "+14155550199", 1, mapOf("sender" to "+14155550199"))

        dispatcher.dispatch(event, "SMS")

        assertEquals(PrincipalRole.UNKNOWN, planner.session?.role)
        assertEquals("SMS", planner.session?.channel)
    }

    @Test
    fun formattedUnknownNumbersShareTheSameNormalizedSession() = runTest {
        val planner = RecordingPlanner()
        val scopes = ScopeRegistry()
        val runtime = AgentRuntime(NoOpEventStore, planner, NoOpReplySender) { _, _ -> "" }
        val dispatcher = CommunicationsDispatcher(EmptyPrincipalDirectory, scopes, runtime) { source ->
            when (source) {
                "(415) 555-0199", "+1 415 555 0199" -> "+14155550199"
                else -> source
            }
        }

        dispatcher.dispatch(AgentEvent("first", "sms.received", "(415) 555-0199", 1), "SMS")
        dispatcher.dispatch(AgentEvent("second", "sms.received", "+1 415 555 0199", 2), "SMS")

        assertEquals(
            listOf("unknown:+14155550199", "unknown:+14155550199"),
            planner.sessions.map(ScopedAgentSession::principalId),
        )
        assertEquals(planner.sessions[0], planner.sessions[1])
    }

    @Test
    fun notificationSourceUsesStablePackagePrincipalWithoutPhoneNormalization() = runTest {
        val planner = RecordingPlanner()
        val scopes = ScopeRegistry()
        val dispatcher = CommunicationsDispatcher(EmptyPrincipalDirectory, scopes, runtimeFor(planner, scopes)) { source -> source }

        dispatcher.dispatch(AgentEvent("notification", "notification.posted", "com.example.mail", 1), "NOTIFICATION")

        assertEquals("notification:com.example.mail", planner.session?.principalId)
        assertEquals(PrincipalRole.UNKNOWN, planner.session?.role)
    }

    @Test
    fun callDispatchUsesTelephoneHandleInsteadOfOpaqueCallId() = runTest {
        val planner = RecordingPlanner()
        val scopes = ScopeRegistry()
        val known = Principal("alice", "+14155550100", PrincipalRole.KNOWN)
        val dispatcher = CommunicationsDispatcher(
            SinglePrincipalDirectory(known),
            scopes,
            runtimeFor(planner, scopes),
        )
        val event = AgentEvent(
            id = "call-state",
            type = "call.state",
            source = "telecom:opaque-7",
            occurredAtEpochMs = 1,
            payload = mapOf(
                "callId" to "telecom:opaque-7",
                "telephoneHandle" to "+14155550100",
            ),
        )

        dispatcher.dispatch(event, "CALL")

        assertEquals("alice", planner.session?.principalId)
        assertEquals(PrincipalRole.KNOWN, planner.session?.role)
    }

    private fun runtimeFor(planner: RecordingPlanner, scopes: ScopeRegistry) = AgentRuntime(NoOpEventStore, planner, NoOpReplySender) { _, _ -> "" }
}

private object EmptyPrincipalDirectory : PrincipalDirectory {
    override suspend fun owner(): Principal? = null
    override suspend fun provisionInitialOwner(e164: String): Principal = error("Not supported by this test directory")
    override suspend fun lookup(e164: String): Principal? = null
    override suspend fun list(): List<Principal> = emptyList()
    override suspend fun upsert(principal: Principal) = Unit
    override suspend fun removeKnown(e164: String): Boolean = false
}

private class SinglePrincipalDirectory(private val principal: Principal) : PrincipalDirectory {
    override suspend fun owner(): Principal? = null
    override suspend fun provisionInitialOwner(e164: String): Principal = error("Not supported by this test directory")
    override suspend fun lookup(e164: String): Principal? = principal.takeIf { it.e164 == e164 }
    override suspend fun list(): List<Principal> = listOf(principal)
    override suspend fun upsert(principal: Principal) = Unit
    override suspend fun removeKnown(e164: String): Boolean = false
}

/** Non-owner sessions end at the audit log; rebuild the resolved session from each record. */
private class RecordingPlanner : AuditStore {
    var session: ScopedAgentSession? = null
    val sessions = mutableListOf<ScopedAgentSession>()

    override suspend fun append(record: com.fsaint.androidagent.model.AuditRecord) {
        val sessionId = requireNotNull(record.sessionId)
        val scopeId = requireNotNull(record.scopeId)
        val resolved = ScopedAgentSession(sessionId, requireNotNull(record.principalId), PrincipalRole.valueOf(scopeId.uppercase()),
            scopeId, sessionId.substringAfterLast(':'), "", 0)
        session = resolved
        sessions += resolved
    }
}

private object NoOpEventStore : EventStore {
    override suspend fun enqueue(event: AgentEvent) = Unit
    override suspend fun markCompleted(eventId: String) = Unit
}

private object NoOpAuditStore : AuditStore {
    override suspend fun append(record: com.fsaint.androidagent.model.AuditRecord) = Unit
}

private object NoOpReplySender : ReplySender {
    override suspend fun send(channel: String, recipient: String, text: String) = Unit
}
