package com.fsaint.androidagent.capabilities.camera

import kotlinx.coroutines.CompletableDeferred

/**
 * Owns the active recording and its finished clip under one lock, so a caller's stop and the
 * recorder's own limit stop never miss each other: a stop that arrives while the limit path is
 * still finishing waits for that clip instead of reporting "not found".
 */
internal class VideoStopHandoff<V : Any, C : Any>(private val discard: (C) -> Unit) {
    sealed interface Taken<out V, out C> {
        data class Collected<C>(val clip: C) : Taken<Nothing, C>
        data class Active<V>(val video: V) : Taken<V, Nothing>
        data object None : Taken<Nothing, Nothing>
    }

    private val lock = Any()
    private var active: V? = null
    private var completed: C? = null
    private var finishing: CompletableDeferred<Unit>? = null
    private var starting = false

    /** Claims the recorder for a new recording; false while one is starting, recording or finishing. */
    fun tryStart(): Boolean = synchronized(lock) {
        if (starting || active != null || finishing != null) return false
        starting = true
        completed?.let(discard)
        completed = null
        true
    }

    fun startFinished() = synchronized(lock) { starting = false }
    fun activate(video: V) = synchronized(lock) { active = video }
    fun recording(): Boolean = synchronized(lock) { active != null }

    /** Limit path: finishes the recording and keeps its clip for the next [take]. [finish] returns null on failure. */
    fun finishAtLimit(finish: (V) -> C?) {
        val (video, done) = synchronized(lock) {
            val video = active ?: return
            active = null
            video to CompletableDeferred<Unit>().also { finishing = it }
        }
        val clip = try { finish(video) } finally {
            // Always release waiters, even if finishing threw.
            synchronized(lock) { finishing = null }
        }
        synchronized(lock) { completed = clip }
        done.complete(Unit)
    }

    suspend fun take(): Taken<V, C> {
        while (true) {
            val pending = synchronized(lock) {
                completed?.let { completed = null; return Taken.Collected(it) }
                active?.let { active = null; return Taken.Active(it) }
                finishing ?: return Taken.None
            }
            pending.await()
        }
    }
}
