package com.fsaint.androidagent.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class RetentionPolicyTest {
    private val day = 24L * 3600 * 1000
    private val now = 100 * day

    @Test fun pruneDeletesRowsOlderThan30Days() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val events = db.eventDao()
            events.insert(EventEntity("old", "t", "s", now - 31 * day, byteArrayOf(), "COMPLETED"))
            events.insert(EventEntity("old-pending", "t", "s", now - 31 * day, byteArrayOf(), "PENDING"))
            events.insert(EventEntity("new", "t", "s", now - 1 * day, byteArrayOf(), "COMPLETED"))
            events.insertToolEffect(ToolEffectEntity("old:fx", "old", "tool", "COMPLETED", null, true, null, false, "VERIFIED"))
            events.insertToolEffect(ToolEffectEntity("new:fx", "new", "tool", "COMPLETED", null, true, null, false, "VERIFIED"))
            db.auditRecordDao().insert(AuditRecordEntity("a-old", now - 31 * day, null, null, null, null, null, "t", "ALLOW", "VERIFIED", null))
            db.auditRecordDao().insert(AuditRecordEntity("a-new", now - 1 * day, null, null, null, null, null, "t", "ALLOW", "VERIFIED", null))
            db.durableStateDao().putConversation(ConversationMessageEntity("c-old", "s", now - 31 * day, byteArrayOf()))
            db.durableStateDao().putConversation(ConversationMessageEntity("c-new", "s", now - 1 * day, byteArrayOf()))

            val report = RetentionPolicy(db, nowMs = { now }).prune()

            assertEquals(null, events.deliveryState("old"))
            assertEquals("PENDING", events.deliveryState("old-pending"))
            assertEquals("COMPLETED", events.deliveryState("new"))
            assertEquals(null, events.toolEffect("old:fx"))
            assertTrue(events.toolEffect("new:fx") != null)
            assertEquals(listOf("a-new"), db.auditRecordDao().all().map { it.id })
            assertEquals(listOf("c-new"), db.durableStateDao().conversation("s").map { it.id })
            assertEquals(RetentionReport(events = 1, toolEffects = 1, audit = 1, conversation = 1), report)
        } finally { db.close() }
    }

    @Test fun pruneReleasesArtifactsOfChatsArchivedOver30DaysAgo() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            var clock = now
            val chats = ChatRepository(db) { clock }
            val chat = chats.outside("owner")
            chats.begin("owner", chat.id, "r1", "look", "CAPTURE", artifactId = "artifact_a")
            chats.finish("owner", "r1", "a cup", "COMPLETE")
            chats.newOutside("owner")

            clock = now + 1 * day
            assertTrue("artifact_a" in chats.attachmentReferences(retainArchivedSince = clock - 30 * day))
            clock = now + 31 * day
            assertFalse("artifact_a" in chats.attachmentReferences(retainArchivedSince = clock - 30 * day))
        } finally { db.close() }
    }
}
