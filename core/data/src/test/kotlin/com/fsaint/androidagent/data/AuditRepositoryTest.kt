package com.fsaint.androidagent.data

import androidx.test.core.app.ApplicationProvider
import com.fsaint.androidagent.model.AuditRecord
import com.fsaint.androidagent.model.AuthorizationDecision
import com.fsaint.androidagent.model.VerificationState
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
class AuditRepositoryTest {
    @Test fun duplicateRecordForARepostedEventIsIgnoredNotFatal() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val audit = AuditRepository(db.auditRecordDao())
            val record = AuditRecord("notification:k:1:recorded", 1, "notification:k:1", "notification:pkg", "unknown", "s",
                tool = "notification.posted", authorization = AuthorizationDecision.ALLOW, verification = VerificationState.UNVERIFIED, result = "recorded")

            audit.append(record)
            audit.append(record)

            assertEquals(1, db.auditRecordDao().all().size)
        } finally { db.close() }
    }
}
