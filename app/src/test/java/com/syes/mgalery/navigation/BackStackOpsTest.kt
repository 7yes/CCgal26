package com.syes.mgalery.navigation

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackStackOpsTest {

    private fun stackOf(vararg keys: NavKey) = NavBackStack<NavKey>(*keys)

    @Test
    fun `push ignores the same key on top`() {
        val stack = stackOf(HomeKey, DetailsKey(1))
        stack.push(DetailsKey(1))
        assertEquals(listOf<NavKey>(HomeKey, DetailsKey(1)), stack.toList())
    }

    @Test
    fun `push adds a different key`() {
        val stack = stackOf(HomeKey)
        stack.push(SettingsKey)
        assertEquals(listOf<NavKey>(HomeKey, SettingsKey), stack.toList())
    }

    @Test
    fun `popThrough removes the key and everything above it`() {
        val viewer = ViewerKey(AlbumRef.All, 1)
        val stack = stackOf(HomeKey, viewer, DetailsKey(1))
        stack.popThrough(viewer)
        assertEquals(listOf<NavKey>(HomeKey), stack.toList())
    }

    @Test
    fun `popThrough is a no-op when the key is gone`() {
        val viewer = ViewerKey(AlbumRef.All, 1)
        val stack = stackOf(HomeKey, viewer)
        stack.popThrough(viewer)
        stack.popThrough(viewer)
        assertEquals(listOf<NavKey>(HomeKey), stack.toList())
    }

    @Test
    fun `a viewer sheet for another picture than the one shown is stale`() {
        assertTrue(sheetIsStale(ViewerTagsKey(1), currentMediaId = 2))
        assertTrue(sheetIsStale(DetailsKey(1), currentMediaId = 2))
    }

    @Test
    fun `a viewer sheet for the picture shown is not stale`() {
        assertFalse(sheetIsStale(ViewerTagsKey(1), currentMediaId = 1))
        assertFalse(sheetIsStale(DetailsKey(1), currentMediaId = 1))
    }

    @Test
    fun `no sheet is stale while the viewer is still loading`() {
        assertFalse(sheetIsStale(ViewerTagsKey(1), currentMediaId = null))
        assertFalse(sheetIsStale(DetailsKey(1), currentMediaId = null))
    }

    @Test
    fun `only viewer sheets go stale`() {
        assertFalse(sheetIsStale(ViewerKey(AlbumRef.All, 1), currentMediaId = 2))
        assertFalse(sheetIsStale(TagPickerKey(listOf(1)), currentMediaId = 2))
        assertFalse(sheetIsStale(null, currentMediaId = 2))
    }
}
