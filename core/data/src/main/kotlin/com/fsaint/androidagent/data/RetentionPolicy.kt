package com.fsaint.androidagent.data

import androidx.room.withTransaction

data class RetentionReport(val events: Int, val toolEffects: Int, val audit: Int, val conversation: Int)

/** Deletes completed records older than [maxAgeMs]. Undelivered events are always kept. */
class RetentionPolicy(
    private val database: AgentDatabase,
    private val nowMs: () -> Long = System::currentTimeMillis,
    val maxAgeMs: Long = 30L * 24 * 3600 * 1000,
) {
    fun cutoff(): Long = nowMs() - maxAgeMs

    suspend fun prune(): RetentionReport = database.withTransaction {
        val cutoff = cutoff()
        val events = database.eventDao()
        val toolEffects = events.deleteToolEffectsOfCompletedBefore(cutoff)
        events.deletePendingRepliesOfCompletedBefore(cutoff)
        RetentionReport(
            events = events.deleteCompletedBefore(cutoff),
            toolEffects = toolEffects,
            audit = database.auditRecordDao().deleteBefore(cutoff),
            conversation = database.durableStateDao().deleteConversationBefore(cutoff),
        )
    }
}
