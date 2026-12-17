package com.arbdevai.sstiker

import org.junit.Assert.assertEquals
import org.junit.Test

class PackWaStateTest {
    @Test
    fun `belum masuk WA tidak diperingatkan`() {
        assertEquals(
            PackWaState.NOT_IN_WA,
            packWaState(waInstalled = true, waWhitelisted = false, w4bInstalled = false, w4bWhitelisted = null),
        )
        assertEquals(
            PackWaState.NOT_IN_WA,
            packWaState(waInstalled = false, waWhitelisted = null, w4bInstalled = false, w4bWhitelisted = null),
        )
    }

    @Test
    fun `sudah masuk WA atau Business diperingatkan`() {
        assertEquals(
            PackWaState.IN_WA,
            packWaState(waInstalled = true, waWhitelisted = true, w4bInstalled = false, w4bWhitelisted = null),
        )
        assertEquals(
            PackWaState.IN_WA,
            packWaState(waInstalled = true, waWhitelisted = false, w4bInstalled = true, w4bWhitelisted = true),
        )
    }

    @Test
    fun `tidak bisa dicek tetap diperingatkan`() {
        assertEquals(
            PackWaState.UNKNOWN,
            packWaState(waInstalled = true, waWhitelisted = null, w4bInstalled = false, w4bWhitelisted = null),
        )
    }
}
