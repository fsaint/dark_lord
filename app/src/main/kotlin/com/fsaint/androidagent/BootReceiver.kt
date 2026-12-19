package com.fsaint.androidagent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

fun interface BackgroundRuntimeRestoreScheduler {
    fun enqueue(context: Context)
}

class BootReceiver : BroadcastReceiver() {
    // Runtime recovery never restarts media jobs; their manager restores active media as INTERRUPTED.
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_USER_UNLOCKED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val application = context.applicationContext as? DarkLordApplication
                application?.initializeAfterUnlock()
                // An app update kills the runtime; it must not undo the owner's own Stop.
                if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED && application?.runtimeStoppedByOwner == true) return
                // Android only guarantees a background service start while this broadcast is being
                // handled. The worker below is the retry if it is refused anyway.
                runCatching { application?.startBackgroundRuntime() }
                    .onFailure { Log.w("DarkLordRuntime", "start refused: ${it::class.simpleName}") }
                scheduler.enqueue(context)
            }
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            null -> return
            else -> return
        }
    }

    companion object {
        @Volatile
        internal var scheduler: BackgroundRuntimeRestoreScheduler = defaultScheduler()

        private fun defaultScheduler(): BackgroundRuntimeRestoreScheduler =
            BackgroundRuntimeRestoreScheduler { context ->
                WorkManager.getInstance(context).enqueueUniqueWork(
                    RuntimeRestoreWorker.UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<RuntimeRestoreWorker>().build(),
                )
            }
    }
}
