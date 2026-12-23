package com.me2.android.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendReachabilityTest {
    @Test
    fun backoffCreceYSeTopeaEn30s() {
        assertEquals(3_000L, BackendReachability.backoffMs(1))
        assertEquals(6_000L, BackendReachability.backoffMs(2))
        assertEquals(12_000L, BackendReachability.backoffMs(3))
        assertEquals(24_000L, BackendReachability.backoffMs(4))
        assertEquals(30_000L, BackendReachability.backoffMs(5))
        assertEquals(30_000L, BackendReachability.backoffMs(50))
        assertEquals(3_000L, BackendReachability.backoffMs(0))
    }

    @Test
    fun sondeoConTimeoutCorto() {
        assertTrue(BackendReachability.PROBE_TIMEOUT_MS <= 3_000)
    }
}
