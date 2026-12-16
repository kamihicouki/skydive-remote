package jp.solutus.skydiveremote.network

import kotlin.math.min
import kotlin.math.pow

enum class DisconnectReason {
    NONE,
    USER_DISCONNECT,
    AUTH_FAILED,
    REMOTE_CLOSED,
    TRANSIENT_NETWORK_ERROR
}

class ReconnectPolicy(
    private val initialDelayMs: Long = 1_200L,
    private val maxDelayMs: Long = 15_000L,
    private val multiplier: Double = 1.85,
    private val maxJitterFraction: Float = 0.15f
) {
    fun shouldAutoReconnect(wantsConnected: Boolean, reason: DisconnectReason): Boolean {
        if (!wantsConnected) return false
        return when (reason) {
            DisconnectReason.USER_DISCONNECT,
            DisconnectReason.AUTH_FAILED -> false

            DisconnectReason.REMOTE_CLOSED,
            DisconnectReason.TRANSIENT_NETWORK_ERROR,
            DisconnectReason.NONE -> true
        }
    }

    /**
     * Computes backoff delay in milliseconds for [attempt] (0-based).
     * [jitterSample] is in -1f..1f (default 0f for deterministic testing).
     */
    fun nextDelayMs(attempt: Int, jitterSample: Float = 0f): Long {
        val safeAttempt = attempt.coerceIn(0, 12)
        val rawDelay = initialDelayMs.toDouble() * multiplier.pow(safeAttempt.toDouble())
        val base = min(rawDelay.toLong(), maxDelayMs)
        val clampedJitter = jitterSample.coerceIn(-1f, 1f) * maxJitterFraction
        val jittered = (base * (1f + clampedJitter)).toLong()
        return jittered.coerceIn(initialDelayMs / 2, maxDelayMs)
    }
}
