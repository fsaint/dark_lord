package com.fsaint.androidagent.communications

import android.content.Context
import android.os.PowerManager

/** Stops the CPU from sleeping between receiving a message and finishing its answer. */
class WakeLockKeepAwake(context: Context) : KeepAwake {
    private val power = context.getSystemService(PowerManager::class.java)
    private val tag = "${context.packageName}:inbox"

    override fun nudge() { newLock().acquire(HANDOFF_MS) }

    override suspend fun <T> during(block: suspend () -> T): T {
        val lock = newLock().apply { acquire(MAX_ANSWER_MS) }
        try { return block() } finally { if (lock.isHeld) lock.release() }
    }

    private fun newLock() = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply { setReferenceCounted(false) }

    private companion object {
        const val HANDOFF_MS = 10_000L
        /** A 240 s chat turn plus the reply's send retries, with a margin. */
        const val MAX_ANSWER_MS = 10 * 60_000L
    }
}
