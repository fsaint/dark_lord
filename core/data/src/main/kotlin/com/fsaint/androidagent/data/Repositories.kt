package com.fsaint.androidagent.data

import com.fsaint.androidagent.model.AgentEvent
import com.fsaint.androidagent.model.AuditRecord
import com.fsaint.androidagent.model.AuthorizationDecision
import com.fsaint.androidagent.model.DeliveryState
import com.fsaint.androidagent.model.PrincipalRole
import com.fsaint.androidagent.model.VerificationState
import com.fsaint.androidagent.policy.Principal
import com.fsaint.androidagent.policy.PrincipalDirectory
import com.fsaint.androidagent.runtime.AuditStore
import com.fsaint.androidagent.runtime.EventStore
import com.fsaint.androidagent.runtime.Escalation
import com.fsaint.androidagent.runtime.EscalationStore
import com.fsaint.androidagent.runtime.OwnerDecision
import com.fsaint.androidagent.runtime.PendingReply
import com.fsaint.androidagent.runtime.ToolEffectReservation
import com.fsaint.androidagent.runtime.ToolIdempotencyKey
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolError
import com.fsaint.androidagent.model.ToolResult
import java.nio.charset.StandardCharsets
import com.fsaint.androidagent.runtime.toolPayloadJson
import kotlinx.serialization.json.*

class EventRepository(private val dao: EventDao) : EventStore {
    override suspend fun enqueue(event: AgentEvent) {
        if (dao.deliveryState(event.id) != null) return
        dao.insert(
            EventEntity(
                id = event.id,
                type = event.type,
                source = event.source,
                occurredAtEpochMs = event.occurredAtEpochMs,
                payload = EventPayloadCodec.encode(event.payload),
                deliveryState = DeliveryState.PENDING.name,
            ),
        )
    }

    suspend fun nextPending(): AgentEvent? = dao.nextUndelivered()?.toEvent()
    /** Unanswered events of one type in arrival order. */
    suspend fun pending(type: String): List<AgentEvent> = dao.pending(type).map { it.toEvent() }
    /** Closes every open event without acting on it. */
    suspend fun completeAll(): Int = dao.completeAll()
    private fun EventEntity.toEvent() = AgentEvent(id, type, source, occurredAtEpochMs, EventPayloadCodec.decode(payload))

    suspend fun contains(eventId: String): Boolean = dao.contains(eventId)
    suspend fun deliveryState(eventId: String): DeliveryState? = dao.deliveryState(eventId)?.let(DeliveryState::valueOf)

    override suspend fun markCompleted(eventId: String) = dao.markCompleted(eventId)

    override suspend fun pendingReply(eventId: String): PendingReply? = dao.pendingReply(eventId)?.let {
        PendingReply(it.eventId, it.channel, it.recipient, it.text.toString(StandardCharsets.UTF_8))
    }

    override suspend fun savePendingReply(reply: PendingReply) {
        dao.putPendingReply(PendingReplyEntity(reply.eventId, reply.channel, reply.recipient, reply.text.toByteArray(StandardCharsets.UTF_8)))
    }

    override suspend fun clearPendingReply(eventId: String) = dao.deletePendingReply(eventId)

    override suspend fun reserveToolEffect(eventId: String, tool: ToolCall, turn: Int): ToolEffectReservation {
        val id = ToolIdempotencyKey.forCall(eventId, turn, tool)
        val inserted = dao.insertToolEffect(ToolEffectEntity(id, eventId, tool.name, TOOL_EFFECT_PENDING, null, false, null, false, VerificationState.UNVERIFIED.name))
        if (inserted != -1L) return ToolEffectReservation.Reserved
        val existing = checkNotNull(dao.toolEffect(id))
        return when (existing.state) {
            TOOL_EFFECT_COMPLETED -> ToolEffectReservation.Completed(
                ToolResult(
                    success = existing.success,
                    payload = existing.payload?.toString(StandardCharsets.UTF_8)?.let { stored ->
                        if (stored.startsWith(TOOL_PAYLOAD_PREFIX)) {
                            val value = Json.parseToJsonElement(stored.removePrefix(TOOL_PAYLOAD_PREFIX))
                            if (value is JsonPrimitive && value.isString) value.content else if (value is JsonNull) null else value
                        } else stored
                    },
                    error = existing.error?.let(ToolError::valueOf),
                    recoverable = existing.recoverable,
                    verification = VerificationState.valueOf(existing.verification),
                ),
            )
            else -> ToolEffectReservation.Pending
        }
    }

    override suspend fun completeToolEffect(eventId: String, tool: ToolCall, turn: Int, result: ToolResult<Any>) {
        dao.completeToolEffect(
            ToolIdempotencyKey.forCall(eventId, turn, tool),
            (TOOL_PAYLOAD_PREFIX + toolPayloadJson(result.payload).toString()).toByteArray(StandardCharsets.UTF_8),
            result.success,
            result.error?.name,
            result.recoverable,
            result.verification.name,
        )
    }

    private companion object {
        const val TOOL_PAYLOAD_PREFIX = "DL_TOOL_PAYLOAD_V1\n"
        const val TOOL_EFFECT_PENDING = "PENDING"
        const val TOOL_EFFECT_COMPLETED = "COMPLETED"
    }
}

class AuditRepository(private val dao: AuditRecordDao) : AuditStore {
    override suspend fun append(record: AuditRecord) {
        dao.insert(
            AuditRecordEntity(
                id = record.id, occurredAtEpochMs = record.occurredAtEpochMs, eventId = record.eventId,
                principalId = record.principalId, scopeId = record.scopeId, sessionId = record.sessionId,
                skillId = record.skillId, tool = record.tool, authorization = record.authorization.name,
                verification = record.verification.name, result = record.result?.toByteArray(StandardCharsets.UTF_8),
            ),
        )
    }

    suspend fun list(): List<AuditRecord> = dao.all().map { entity ->
        AuditRecord(
            id = entity.id, occurredAtEpochMs = entity.occurredAtEpochMs, eventId = entity.eventId,
            principalId = entity.principalId, scopeId = entity.scopeId, sessionId = entity.sessionId,
            skillId = entity.skillId, tool = entity.tool,
            authorization = AuthorizationDecision.valueOf(entity.authorization),
            verification = VerificationState.valueOf(entity.verification),
            result = entity.result?.toString(StandardCharsets.UTF_8),
        )
    }
}

class DurableStateRepository(private val dao: DurableStateDao) {
    suspend fun save(value: PrincipalEntity) = dao.putPrincipal(value)
    suspend fun save(value: ScopeGrantEntity) = dao.putScopeGrant(value)
    suspend fun save(value: SessionEntity) = dao.putSession(value)
    suspend fun save(value: ConversationMessageEntity) = dao.putConversation(value)
    suspend fun conversation(sessionId: String): List<ConversationMessageEntity> = dao.conversation(sessionId)
    suspend fun save(value: MemoryEntryEntity) = dao.putMemory(value)
    suspend fun save(value: ScheduleEntity) = dao.putSchedule(value)
    suspend fun save(value: CapabilityStatusEntity) = dao.putCapabilityStatus(value)
    suspend fun save(value: McpConfigurationEntity) = dao.putMcpConfiguration(value)
    suspend fun mcpConfigurations(): List<McpConfigurationEntity> = dao.mcpConfigurations()
    suspend fun deleteMcpConfiguration(id: String): Boolean = dao.deleteMcpConfiguration(id) > 0
    suspend fun save(value: OAuthMetadataEntity) = dao.putOAuthMetadata(value)
    suspend fun save(value: SkillEntity) = dao.putSkill(value)
    suspend fun save(value: SkillVersionEntity) = dao.putSkillVersion(value)
    suspend fun save(value: SkillUpdateAttemptEntity) = dao.putSkillUpdateAttempt(value)
    suspend fun save(value: EscalationEntity) = dao.putEscalation(value)
    suspend fun save(value: ToolExecutionEntity) = dao.putToolExecution(value)
    suspend fun save(value: VerificationOutcomeEntity) = dao.putVerificationOutcome(value)
}

class PrincipalRepository(
    private val dao: DurableStateDao,
) : PrincipalDirectory {
    override suspend fun owner(): Principal? = dao.owner()?.toPrincipal()

    override suspend fun provisionInitialOwner(e164: String): Principal {
        require(E164.matches(e164)) { "Initial owner requires an E.164 number" }
        return dao.provisionInitialOwner(
            PrincipalEntity(
                id = "owner:$e164",
                e164 = e164,
                role = PrincipalRole.OWNER.name,
                displayName = "Owner",
                content = null,
            ),
        ).toPrincipal()
    }

    override suspend fun lookup(e164: String): Principal {
        val source = e164.trim()
        return dao.principalByE164(source)?.toPrincipal()
            ?: Principal("unknown:$source", source, PrincipalRole.UNKNOWN)
    }

    override suspend fun list(): List<Principal> = dao.principals().map { it.toPrincipal() }

    override suspend fun upsert(principal: Principal) {
        val e164 = requireNotNull(principal.e164) { "Persisted principals require an E.164 number" }
        val normalized = e164.trim()
        require(E164.matches(normalized)) { "Persisted principals require an E.164 number" }
        val existing = dao.principalByE164(normalized)
        require(existing == null || existing.id == principal.id) { "A principal already uses $normalized" }
        dao.putPrincipal(
            PrincipalEntity(
                id = principal.id,
                e164 = normalized,
                role = principal.role.name,
                displayName = principal.id,
                content = null,
            ),
        )
    }

    override suspend fun removeKnown(e164: String): Boolean = dao.deleteKnown(e164.trim()) > 0

    private fun PrincipalEntity.toPrincipal(): Principal = Principal(id, e164, PrincipalRole.valueOf(role))

    private companion object {
        val E164 = Regex("\\+[1-9]\\d{1,14}")
    }
}

class EscalationRepository(private val dao: DurableStateDao) : EscalationStore {
    override suspend fun save(escalation: Escalation) {
        dao.putEscalation(EscalationEntity(escalation.id, escalation.sessionId, "OPEN", EventPayloadCodec.encode(mapOf("channel" to escalation.channel, "recipient" to escalation.recipient, "question" to escalation.question, "reason" to escalation.reason, "proposedAction" to escalation.proposedAction))))
    }

    override suspend fun resolve(id: String, decision: OwnerDecision): Escalation? {
        val entity = dao.escalation(id) ?: return null
        if (entity.status != "OPEN") return null
        dao.updateEscalationStatus(id, decision.name)
        val fields = EventPayloadCodec.decode(entity.payload)
        val channel = fields["channel"] ?: entity.sessionId.substringAfterLast(':', "SMS")
        return Escalation(entity.id, entity.sessionId, channel, fields.getValue("recipient"), fields.getValue("question"), fields.getValue("reason"), fields.getValue("proposedAction"))
    }
}

private object EventPayloadCodec {
    fun encode(payload: Map<String, String>): ByteArray = payload.entries.joinToString("\n") { "${it.key}\u0000${it.value}" }.toByteArray(StandardCharsets.UTF_8)
    fun decode(payload: ByteArray): Map<String, String> = payload.toString(StandardCharsets.UTF_8)
        .lineSequence().filter { it.isNotEmpty() }.associate { line -> line.substringBefore('\u0000') to line.substringAfter('\u0000') }
}
