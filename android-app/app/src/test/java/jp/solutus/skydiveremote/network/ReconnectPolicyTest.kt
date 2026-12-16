package jp.solutus.skydiveremote.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectPolicyTest {
    private val policy = ReconnectPolicy(
        initialDelayMs = 1_200L,
        maxDelayMs = 15_000L,
        multiplier = 2.0,
        maxJitterFraction = 0.15f
    )

    @Test
    fun `does not auto reconnect on user disconnect or auth failure`() {
        assertFalse(policy.shouldAutoReconnect(wantsConnected = false, reason = DisconnectReason.TRANSIENT_NETWORK_ERROR))
        assertFalse(policy.shouldAutoReconnect(wantsConnected = true, reason = DisconnectReason.USER_DISCONNECT))
        assertFalse(policy.shouldAutoReconnect(wantsConnected = true, reason = DisconnectReason.AUTH_FAILED))
    }

    @Test
    fun `auto reconnects on transient network error and remote close`() {
        assertTrue(policy.shouldAutoReconnect(wantsConnected = true, reason = DisconnectReason.TRANSIENT_NETWORK_ERROR))
        assertTrue(policy.shouldAutoReconnect(wantsConnected = true, reason = DisconnectReason.REMOTE_CLOSED))
    }

    @Test
    fun `exponential backoff grows monotonically and caps at maxDelayMs`() {
        assertEquals(1_200L, policy.nextDelayMs(attempt = 0, jitterSample = 0f))
        assertEquals(2_400L, policy.nextDelayMs(attempt = 1, jitterSample = 0f))
        assertEquals(4_800L, policy.nextDelayMs(attempt = 2, jitterSample = 0f))
        assertEquals(9_600L, policy.nextDelayMs(attempt = 3, jitterSample = 0f))
        assertEquals(15_000L, policy.nextDelayMs(attempt = 4, jitterSample = 0f))
        assertEquals(15_000L, policy.nextDelayMs(attempt = 10, jitterSample = 0f))
    }

    @Test
    fun `jitter stays bounded within configured range`() {
        val low = policy.nextDelayMs(attempt = 1, jitterSample = -1f)
        val high = policy.nextDelayMs(attempt = 1, jitterSample = 1f)
        assertTrue(low in 1_900L..2_400L)
        assertTrue(high in 2_400L..2_800L)
    }
}
