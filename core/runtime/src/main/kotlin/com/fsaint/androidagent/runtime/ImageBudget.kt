package com.fsaint.androidagent.runtime

/** Bounds the photos resent to the model on every tool round of a chat turn. */
object ImageBudget {
    const val MAX_IMAGES = 3
    const val MAX_BYTES = 1_500_000
    /** Longest side, in pixels, of a photo re-encoded for the model. */
    const val MAX_DIMENSION = 1024
    const val JPEG_QUALITY = 80
    const val CHAT_TURN_TIMEOUT_MS = 240_000L
}
