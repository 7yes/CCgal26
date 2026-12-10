package com.syes.mgalery.domain.policy

import org.junit.Assert.assertEquals
import org.junit.Test

class GridColumnsTest {

    @Test
    fun `clamps to the 2 to 6 range`() {
        assertEquals(2, GridColumns.clamp(1))
        assertEquals(3, GridColumns.clamp(3))
        assertEquals(6, GridColumns.clamp(9))
    }
}
