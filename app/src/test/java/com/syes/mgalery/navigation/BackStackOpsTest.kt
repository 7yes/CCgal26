package com.syes.mgalery.navigation

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import org.junit.Assert.assertEquals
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
}
