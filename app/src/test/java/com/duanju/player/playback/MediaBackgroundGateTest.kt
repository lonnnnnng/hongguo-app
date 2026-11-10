package com.duanju.player.playback

import org.junit.Assert.*
import org.junit.Test

class MediaBackgroundGateTest {
    @Test fun preparationFailureReturnsGateEvenWithoutPublishingMedia() {
        val values = mutableListOf<Boolean>()
        val gate = MediaBackgroundGate { values += it }
        val lease = gate.acquire()
        assertEquals(listOf(false), values)
        lease.close(); lease.close(); lease.allow(false)
        assertEquals(listOf(false, true), values)
    }
    @Test fun oldPageCannotChangeNewPagePolicyAndPrefetchHandoffCanRun() {
        val values = mutableListOf<Boolean>()
        val gate = MediaBackgroundGate { values += it }
        val old = gate.acquire()
        val current = gate.acquire()
        current.allow(true)
        old.allow(false); old.close()
        assertEquals(listOf(false, true), values)
        current.allow(false); current.close()
        assertEquals(listOf(false, true, false, true), values)
    }
}
