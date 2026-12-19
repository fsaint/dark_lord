package com.fsaint.androidagent

import android.content.Context
import androidx.core.content.ContextCompat
import com.fsaint.androidagent.artifacts.ArtifactMetadata
import com.fsaint.androidagent.artifacts.ArtifactStore
import com.fsaint.androidagent.capabilities.audio.AudioFileRecorder
import com.fsaint.androidagent.capabilities.camera.VideoClip
import com.fsaint.androidagent.capabilities.camera.VideoStartRequest
import com.fsaint.androidagent.communications.KeepAwake
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolError
import com.fsaint.androidagent.model.ToolResult
import com.fsaint.androidagent.model.VerificationState
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withTimeoutOrNull

enum class BackgroundJobStatus { STARTING, RUNNING, STOPPING, COMPLETED, FAILED, CANCELLED, INTERRUPTED }

data class BackgroundJob(
    val id: String,
    val type: String,
    val status: BackgroundJobStatus,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val config: Map<String, String> = emptyMap(),
    val progress: String? = null,
    val artifact: ArtifactMetadata? = null,
    val error: String? = null,
    /** What happened to a recording the owner asked to receive; null when it is only saved. */
    val delivery: String? = null,
)

interface BackgroundJobStateStore { fun load(): List<BackgroundJob>; fun save(job: BackgroundJob) }
/** Owns the typed foreground-service transition required before recording can touch media. */
interface MediaJobForeground { suspend fun start(jobId: String, video: Boolean); fun stop(jobId: String) }

/** Sends a finished recording to the owner, so nothing has to wait or poll for it. */
interface RecordingDelivery {
    /** Why nothing can be sent right now, or null when ready. */
    suspend fun problem(): String?
    suspend fun send(artifactId: String): ToolResult<Any>
    suspend fun tell(text: String)
}

/** One process-wide lease shared by background jobs and the direct media controls. */
interface MediaResourceLease {
    fun tryAcquire(owner: String): Boolean
    fun release(owner: String)
    fun isOwner(owner: String): Boolean
}

class MediaResourceCoordinator : MediaResourceLease {
    private val lock = Any()
    private var owner: String? = null

    override fun tryAcquire(owner: String): Boolean = synchronized(lock) {
        if (this.owner != null) false else { this.owner = owner; true }
    }

    override fun release(owner: String) = synchronized(lock) {
        if (this.owner == owner) this.owner = null
    }

    override fun isOwner(owner: String): Boolean = synchronized(lock) { this.owner == owner }
}

internal class SharedPreferencesBackgroundJobStateStore(context: Context) : BackgroundJobStateStore {
    private val preferences = context.getSharedPreferences("background_jobs", Context.MODE_PRIVATE)
    override fun load(): List<BackgroundJob> = preferences.all.keys.filter { it.endsWith(".type") }.mapNotNull { key ->
        val id = key.removeSuffix(".type")
        val type = preferences.getString(key, null) ?: return@mapNotNull null
        val status = preferences.getString("$id.status", null)?.let { runCatching { BackgroundJobStatus.valueOf(it) }.getOrNull() } ?: BackgroundJobStatus.INTERRUPTED
        BackgroundJob(id, type, status, preferences.getLong("$id.created", System.currentTimeMillis()), preferences.getLong("$id.updated", System.currentTimeMillis()))
    }
    override fun save(job: BackgroundJob) { preferences.edit().putString("${job.id}.type", job.type).putString("${job.id}.status", job.status.name).putLong("${job.id}.created", job.createdAtEpochMs).putLong("${job.id}.updated", job.updatedAtEpochMs).apply() }
}

internal class AndroidMediaJobForeground(private val context: Context) : MediaJobForeground {
    private val acknowledgements = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    override suspend fun start(jobId: String, video: Boolean) {
        val acknowledgement = CompletableDeferred<Unit>()
        check(acknowledgements.putIfAbsent(jobId, acknowledgement) == null) { "Media foreground already requested for $jobId" }
        try {
            ContextCompat.startForegroundService(context, AgentRuntimeService.mediaIntent(context, jobId, video))
            checkNotNull(withTimeoutOrNull(5_000) { acknowledgement.await() }) { "Android did not allow recording to start" }
        } finally {
            acknowledgements.remove(jobId, acknowledgement)
        }
    }

    fun acknowledge(jobId: String) { acknowledgements[jobId]?.complete(Unit) }
    fun refuse(jobId: String, reason: String) { acknowledgements[jobId]?.completeExceptionally(IllegalStateException(reason)) }
    override fun stop(jobId: String) { context.startService(AgentRuntimeService.stopMediaIntent(context, jobId)) }
}

/** Unified lifecycle for work that outlives one model/tool turn. */
class BackgroundJobManager(
    private val artifacts: ArtifactStore,
    private val audio: AudioFileRecorder,
    private val scope: CoroutineScope,
    private val startVideo: suspend (VideoStartRequest) -> ToolResult<Unit>,
    private val stopVideo: suspend () -> ToolResult<VideoClip>,
    private val stateStore: BackgroundJobStateStore,
    private val mediaForeground: MediaJobForeground,
    private val mediaLease: MediaResourceLease,
    private val delivery: RecordingDelivery? = null,
    private val keepAwake: KeepAwake = KeepAwake.None,
    private val pythonExecutor: (suspend (Map<String, String>) -> ToolResult<Any>)? = null,
) {
    private val jobs = ConcurrentHashMap<String, BackgroundJob>()
    private val runners = ConcurrentHashMap<String, Job>()
    private val lock = Any()

    init {
        // A process death ends every in-flight job; nothing resumes it, so it must not look alive.
        stateStore.load().forEach { stored ->
            val restored = if (stored.status in ACTIVE) stored.copy(status = BackgroundJobStatus.INTERRUPTED, updatedAtEpochMs = now(), error = "Process stopped before the job completed") else stored
            jobs[restored.id] = restored
            if (restored != stored) stateStore.save(restored)
        }
    }

    fun handlers(): Map<String, suspend (ToolCall) -> ToolResult<Any>> = mapOf(
        "jobs.start" to { call -> start(call) },
        "jobs.status" to { call -> status(call.arguments["jobId"]) },
        "jobs.list" to { list() },
        "jobs.stop" to { call -> stop(call.arguments["jobId"], call.arguments["type"]) },
        "jobs.cancel" to { call -> cancel(call.arguments["jobId"]) },
    )

    suspend fun start(call: ToolCall): ToolResult<Any> {
        val type = call.arguments["type"]?.trim()?.lowercase().orEmpty()
        if (type !in SUPPORTED_TYPES) return ToolResult(false, error = ToolError.UNSUPPORTED)
        val sendWhenDone = type in EXCLUSIVE_TYPES && call.arguments["sendWhenDone"].toBoolean()
        val undeliverable = if (sendWhenDone) (if (delivery == null) "Telegram is not available" else delivery.problem()) else null
        synchronized(lock) {
            if (type in EXCLUSIVE_TYPES && jobs.values.any { it.type in EXCLUSIVE_TYPES && it.status in ACTIVE }) return ToolResult(false, error = ToolError.DEVICE_BUSY)
            val id = "job_${UUID.randomUUID()}"
            if (type in EXCLUSIVE_TYPES && !mediaLease.tryAcquire(id)) return ToolResult(false, error = ToolError.DEVICE_BUSY)
            val job = BackgroundJob(id, type, BackgroundJobStatus.STARTING, now(), now(), call.arguments - "type",
                delivery = if (undeliverable != null) "$NOT_SENT: $undeliverable The recording is still saved on the phone." else if (sendWhenDone) WILL_SEND else null)
            jobs[id] = job
            stateStore.save(job)
            runners[id] = scope.launch { run(id) }
            return ToolResult(true, job.toPayload(), verification = VerificationState.VERIFIED)
        }
    }

    fun status(id: String?): ToolResult<Any> = id?.let { jobs[it] }?.let { ToolResult(true, it.toPayload(), verification = VerificationState.VERIFIED) }
        ?: ToolResult(false, error = ToolError.NOT_FOUND)

    fun list(): ToolResult<Any> = ToolResult(true, jobs.values.sortedByDescending { it.createdAtEpochMs }.map { it.toPayload() }, verification = VerificationState.VERIFIED)

    suspend fun stop(id: String?, type: String?): ToolResult<Any> {
        val target = id?.let(jobs::get) ?: jobs.values.filter { it.type == type && it.status in ACTIVE }.maxByOrNull { it.createdAtEpochMs }
        ?: return ToolResult(false, error = ToolError.NOT_FOUND)
        if (target.status !in ACTIVE) return ToolResult(true, target.toPayload(), verification = VerificationState.VERIFIED)
        update(target.copy(status = BackgroundJobStatus.STOPPING))
        runners[target.id]?.cancelAndJoin()
        return status(target.id)
    }

    suspend fun cancel(id: String?): ToolResult<Any> = id?.let(jobs::get)?.let { target ->
        runners[target.id]?.cancelAndJoin()
        val cancelled = (jobs[target.id] ?: target).copy(status = BackgroundJobStatus.CANCELLED, updatedAtEpochMs = now())
        update(cancelled)
        ToolResult(true, cancelled.toPayload(), verification = VerificationState.VERIFIED)
    } ?: ToolResult(false, error = ToolError.NOT_FOUND)

    private suspend fun run(id: String) {
        val initial = jobs[id] ?: return
        update(initial.copy(status = BackgroundJobStatus.RUNNING))
        try {
            when (initial.type) {
                "audio" -> runAudio(jobs[id]!!)
                "python" -> {
                    val executor = pythonExecutor ?: throw IllegalStateException("python worker unavailable")
                    val result = executor(initial.config)
                    if (!result.success) throw IllegalStateException(result.error?.name ?: "python execution failed")
                    update(jobs[id]!!.copy(progress = result.payload?.toString()?.take(2_000)))
                }
                "video" -> runVideo(initial)
            }
            if (jobs[id]?.status == BackgroundJobStatus.RUNNING) update(jobs[id]!!.copy(status = BackgroundJobStatus.COMPLETED))
        } catch (_: CancellationException) {
            if (initial.type == "video") {
                val current = jobs[id] ?: return
                try {
                    val artifact = storeVideo(withContext(NonCancellable) { stopVideo().payload ?: throw IllegalStateException("video stop failed") })
                    update(current.copy(status = if (current.status == BackgroundJobStatus.STOPPING) BackgroundJobStatus.COMPLETED else BackgroundJobStatus.CANCELLED, artifact = artifact))
                } catch (t: Throwable) { update(current.copy(status = BackgroundJobStatus.FAILED, error = t.message ?: t::class.simpleName)) }
            } else if (initial.type == "audio") {
                // Any way out must release the microphone; only a graceful stop keeps the recording.
                val recorded = withContext(NonCancellable) { audio.stop() }
                val current = jobs[id] ?: return
                if (current.status == BackgroundJobStatus.STOPPING) {
                    update(runCatching { current.copy(status = BackgroundJobStatus.COMPLETED, artifact = storeAudio(recorded)) }
                        .getOrElse { current.copy(status = BackgroundJobStatus.FAILED, error = it.message ?: it::class.simpleName) })
                } else {
                    recorded?.delete()
                    update(current.copy(status = BackgroundJobStatus.CANCELLED))
                }
            } else if (jobs[id]?.status == BackgroundJobStatus.STOPPING) {
                update(jobs[id]!!.copy(status = BackgroundJobStatus.COMPLETED))
            }
        } catch (t: Throwable) {
            update(jobs[id]!!.copy(status = BackgroundJobStatus.FAILED, error = t.message ?: t::class.simpleName))
        } finally {
            if (initial.type in EXCLUSIVE_TYPES) runCatching { mediaForeground.stop(initial.id) }
            if (initial.type in EXCLUSIVE_TYPES) mediaLease.release(initial.id)
            runners.remove(id)
            // Separate from the runner, so stopping a recording answers at once instead of waiting for the upload.
            scope.launch { deliver(id) }
        }
    }

    private suspend fun deliver(id: String) {
        val job = jobs[id] ?: return
        if (job.delivery != WILL_SEND) return
        val delivery = delivery ?: return
        val artifact = job.artifact
        keepAwake.during {
            if (job.status == BackgroundJobStatus.CANCELLED) {
                update(jobs[id]!!.copy(delivery = "$NOT_SENT: cancelled"))
            } else if (job.status != BackgroundJobStatus.COMPLETED || artifact == null) {
                update(jobs[id]!!.copy(delivery = "$NOT_SENT: nothing was recorded"))
                runCatching { delivery.tell("The ${job.type} recording failed: ${job.error ?: "nothing was recorded"}") }
            } else {
                var result = delivery.send(artifact.id)
                for (wait in RETRY_DELAYS_MS) {
                    if (result.success || !result.recoverable) break
                    delay(wait)
                    result = delivery.send(artifact.id)
                }
                val reason = result.payload?.toString() ?: result.error?.name
                update(jobs[id]!!.copy(delivery = if (result.success) "Sent to Telegram" else "$NOT_SENT: $reason"))
                if (!result.success) runCatching { delivery.tell("I made the ${job.type} recording but couldn't send it. $reason") }
            }
        }
    }

    private suspend fun runVideo(job: BackgroundJob) {
        mediaForeground.start(job.id, video = true)
        val started = startVideo(VideoStartRequest(cameraId = job.config["cameraId"]?.takeIf(String::isNotBlank), maxWidth = job.config["maxWidth"]?.toIntOrNull() ?: 1280, maxHeight = job.config["maxHeight"]?.toIntOrNull() ?: 720, maxDurationMs = job.config["durationMs"]?.toLongOrNull() ?: 60_000, maxBytes = job.config["maxBytes"]?.toIntOrNull()?.coerceAtMost(ArtifactStore.MAX_RECORDING_BYTES.toInt()) ?: 45_000_000))
        if (!started.success) throw IllegalStateException(started.error?.name ?: "video start failed")
        delay(job.config["durationMs"]?.toLongOrNull()?.coerceIn(1, 600_000) ?: 60_000)
        keepAwake.nudge()
        update(jobs[job.id]!!.copy(artifact = storeVideo(stopVideo().payload ?: throw IllegalStateException("video stop failed"))))
    }

    private fun storeVideo(clip: VideoClip): ArtifactMetadata = try {
        require(clip.mimeType == "video/mp4") { "Unexpected video MIME type" }
        artifacts.storeFile(clip.file, clip.mimeType)
    } finally { clip.file.delete() }

    private suspend fun runAudio(job: BackgroundJob) {
        mediaForeground.start(job.id, video = false)
        val duration = job.config["durationMs"]?.toLongOrNull()?.coerceIn(1, MAX_AUDIO_MS) ?: MAX_AUDIO_MS
        val maxBytes = job.config["maxBytes"]?.toLongOrNull()?.coerceIn(64_000, ArtifactStore.MAX_RECORDING_BYTES) ?: ArtifactStore.MAX_RECORDING_BYTES
        // The recorder's own limit is only a backstop in case this process is too busy to stop it on time.
        audio.start(duration + 2_000, maxBytes)?.let { throw IllegalStateException(it.name) }
        delay(duration)
        keepAwake.nudge()
        update(jobs[job.id]!!.copy(artifact = storeAudio(audio.stop())))
    }

    private fun storeAudio(file: File?): ArtifactMetadata = try {
        artifacts.storeFile(file ?: throw IllegalStateException("nothing was recorded"), "audio/mp4")
    } finally { file?.delete() }

    private fun update(job: BackgroundJob) { jobs[job.id] = job.copy(updatedAtEpochMs = now()); stateStore.save(jobs[job.id]!!) }
    private fun now() = System.currentTimeMillis()

    private fun BackgroundJob.toPayload() = mapOf("jobId" to id, "type" to type, "status" to status.name, "createdAtEpochMs" to createdAtEpochMs, "updatedAtEpochMs" to updatedAtEpochMs, "config" to config, "progress" to progress, "artifact" to artifact?.let { mapOf("id" to it.id, "mimeType" to it.mimeType, "sizeBytes" to it.sizeBytes) }, "error" to error, "delivery" to delivery)

    companion object {
        private const val MAX_AUDIO_MS = 3_600_000L
        private const val WILL_SEND = "Will be sent to Telegram when it finishes"
        private const val NOT_SENT = "Not sent"
        private val RETRY_DELAYS_MS = listOf(5_000L, 20_000L, 60_000L)
        val SUPPORTED_TYPES = setOf("audio", "video", "python"); private val EXCLUSIVE_TYPES = setOf("audio", "video"); private val ACTIVE = setOf(BackgroundJobStatus.STARTING, BackgroundJobStatus.RUNNING, BackgroundJobStatus.STOPPING) }
}
