package com.example.gifconverter.editor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailLoaderTest {

    @Test
    fun refillWhenNearestBeyondInterval() {
        assertTrue(
            shouldRefillThumbnails(
                nearestDistanceMs = 5_000L, intervalMs = 2_000L,
                jobActive = false, centerMs = 60_000L,
                lastAttemptCenterMs = Long.MIN_VALUE
            )
        )
    }

    @Test
    fun refillWhenNoThumbnailsAtAll() {
        assertTrue(
            shouldRefillThumbnails(
                nearestDistanceMs = null, intervalMs = 2_000L,
                jobActive = false, centerMs = 0L,
                lastAttemptCenterMs = Long.MIN_VALUE
            )
        )
    }

    @Test
    fun noRefillWhenCoveredOrJobActive() {
        assertFalse(
            shouldRefillThumbnails(
                nearestDistanceMs = 2_000L, intervalMs = 2_000L,
                jobActive = false, centerMs = 60_000L,
                lastAttemptCenterMs = Long.MIN_VALUE
            )
        )
        assertFalse(
            shouldRefillThumbnails(
                nearestDistanceMs = null, intervalMs = 2_000L,
                jobActive = true, centerMs = 60_000L,
                lastAttemptCenterMs = Long.MIN_VALUE
            )
        )
    }

    @Test
    fun noRefillRepeatedlyAtSameFailedRegion() {
        // 上次在 60000 尝试过，中心只挪了 1000（<=间隔）不重复触发
        assertFalse(
            shouldRefillThumbnails(
                nearestDistanceMs = null, intervalMs = 2_000L,
                jobActive = false, centerMs = 61_000L,
                lastAttemptCenterMs = 60_000L
            )
        )
        // 挪出一个间隔后允许再试
        assertTrue(
            shouldRefillThumbnails(
                nearestDistanceMs = null, intervalMs = 2_000L,
                jobActive = false, centerMs = 62_001L,
                lastAttemptCenterMs = 60_000L
            )
        )
    }
}
