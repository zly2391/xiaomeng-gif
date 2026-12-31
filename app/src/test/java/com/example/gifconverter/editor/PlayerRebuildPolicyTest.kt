package com.example.gifconverter.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerRebuildPolicyTest {

    @Test
    fun allowsUpToMaxAttemptsThenStops() {
        val policy = PlayerRebuildPolicy(maxAttempts = 3, windowMs = 30_000L)
        assertTrue(policy.onError(0L))
        assertTrue(policy.onError(1_000L))
        assertTrue(policy.onError(2_000L))
        assertFalse(policy.onError(3_000L))
        assertEquals(3, policy.attemptCount)
    }

    @Test
    fun readyResetsAttempts() {
        val policy = PlayerRebuildPolicy(maxAttempts = 1, windowMs = 30_000L)
        assertTrue(policy.onError(0L))
        assertFalse(policy.onError(1_000L))
        policy.onReady()
        assertTrue(policy.onError(2_000L))
    }

    @Test
    fun windowExpiryResetsAttempts() {
        val policy = PlayerRebuildPolicy(maxAttempts = 1, windowMs = 30_000L)
        assertTrue(policy.onError(0L))
        assertFalse(policy.onError(30_000L))
        // 超出窗口的新出错重新计数
        assertTrue(policy.onError(30_001L))
    }

    @Test
    fun defaultPolicyAllowsThreeRebuilds() {
        val policy = PlayerRebuildPolicy()
        repeat(3) { assertTrue(policy.onError(it * 1_000L)) }
        assertFalse(policy.onError(3_000L))
    }
}
