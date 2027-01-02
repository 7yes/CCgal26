package com.syes.mgalery.data.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultShareNamesTest {
    @Test
    fun `an ordinary name is kept as it is`() {
        assertEquals("IMG_2026 (1).jpg", sanitizeShareName("IMG_2026 (1).jpg"))
        assertEquals("foto de niña.png", sanitizeShareName("foto de niña.png"))
    }

    @Test
    fun `path separators and control characters never survive`() {
        val name = sanitizeShareName("../../etc/pass\\wd\u0000\n\r\t\u007f.jpg")

        assertFalse(name.contains('/'))
        assertFalse(name.contains('\\'))
        assertTrue(name.none { it.isISOControl() })
        assertTrue(name.endsWith(".jpg"))
    }

    @Test
    fun `a name of nothing becomes a neutral one`() {
        assertEquals("item", sanitizeShareName(""))
        assertEquals("item", sanitizeShareName("   "))
        assertEquals("item", sanitizeShareName("."))
        assertEquals("item", sanitizeShareName(".."))
        assertEquals("item", sanitizeShareName(" ... "))
    }

    @Test
    fun `surrounding blanks are trimmed`() {
        assertEquals("a.jpg", sanitizeShareName("  a.jpg \n"))
    }

    @Test
    fun `a long name is cut but keeps its extension`() {
        val name = sanitizeShareName("x".repeat(500) + ".jpeg")

        assertEquals(120, name.length)
        assertTrue(name.endsWith(".jpeg"))
    }

    @Test
    fun `a long name without an extension is cut`() {
        assertEquals(120, sanitizeShareName("y".repeat(500)).length)
    }

    @Test
    fun `bidi overrides, marks and other format characters are replaced`() {
        val evil = "photo‮gpj.exe‬⁦x⁩‎‏​  ﻿y.jpg"

        val name = sanitizeShareName(evil)

        assertEquals("photo_gpj.exe__x_______y.jpg", name)
        assertTrue(name.none { Character.getType(it) == Character.FORMAT.toInt() })
    }

    @Test
    fun `a cut never leaves half a surrogate pair`() {
        // 115 letters, then emojis (two chars each): the cut (116 chars + ".jpg") lands between
        // the halves of the first one.
        val name = sanitizeShareName("a".repeat(115) + "😀".repeat(5) + ".jpg")

        assertTrue(name.endsWith(".jpg"))
        assertEquals(119, name.length)
        for (i in name.indices) {
            if (name[i].isHighSurrogate()) assertTrue(name[i + 1].isLowSurrogate())
            if (name[i].isLowSurrogate()) assertTrue(i > 0 && name[i - 1].isHighSurrogate())
        }
    }

    @Test
    fun `a cut with no extension never ends in a lone high surrogate`() {
        val name = sanitizeShareName("a".repeat(119) + "😀" + "b".repeat(50))

        assertFalse(name.last().isHighSurrogate())
        assertEquals(119, name.length)
    }
}
