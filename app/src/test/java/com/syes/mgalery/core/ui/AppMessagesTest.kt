package com.syes.mgalery.core.ui

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppMessagesTest {

    @Test
    fun `messages posted before anyone listens are kept in order`() = runTest {
        val messages = AppMessages()
        messages.post(AppMessage.NoScreenLock)
        messages.post(AppMessage.HiddenByPrivateTag("Ana"))

        assertEquals(AppMessage.NoScreenLock, messages.messages.first())
        assertEquals(AppMessage.HiddenByPrivateTag("Ana"), messages.messages.first())
    }

    @Test
    fun `a private tag's name never shows while Veil hides private photos`() {
        assertFalse(AppMessage.HiddenByPrivateTag("Ana").mayShow(hidePrivate = true))
        assertTrue(AppMessage.HiddenByPrivateTag("Ana").mayShow(hidePrivate = false))
        assertTrue(AppMessage.NoScreenLock.mayShow(hidePrivate = true))
        assertTrue(AppMessage.UnlockFailed("Too many attempts").mayShow(hidePrivate = true))
    }
}
