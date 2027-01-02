package com.syes.mgalery.domain.policy

import com.syes.mgalery.domain.model.TagNameError
import org.junit.Assert.assertEquals
import org.junit.Test

class TagNamePolicyTest {

    @Test
    fun `the name is trimmed`() {
        assertEquals(
            TagNameCheck.Valid("Beach"),
            TagNamePolicy.validate("  Beach \n", emptyList()),
        )
    }

    @Test
    fun `a blank name is empty`() {
        assertEquals(
            TagNameCheck.Invalid(TagNameError.EMPTY),
            TagNamePolicy.validate("   ", emptyList()),
        )
    }

    @Test
    fun `forty characters is the limit`() {
        val forty = "a".repeat(40)
        assertEquals(TagNameCheck.Valid(forty), TagNamePolicy.validate(forty, emptyList()))
        assertEquals(
            TagNameCheck.Invalid(TagNameError.TOO_LONG),
            TagNamePolicy.validate(forty + "a", emptyList()),
        )
    }

    @Test
    fun `length counts characters, not UTF-16 units`() {
        val forty = "🏖".repeat(40) // 🏖 is two UTF-16 units
        assertEquals(TagNameCheck.Valid(forty), TagNamePolicy.validate(forty, emptyList()))
        assertEquals(
            TagNameCheck.Invalid(TagNameError.TOO_LONG),
            TagNamePolicy.validate(forty + "🏖", emptyList()),
        )
    }

    @Test
    fun `names are unique ignoring case and surrounding spaces`() {
        assertEquals(
            TagNameCheck.Invalid(TagNameError.DUPLICATE),
            TagNamePolicy.validate("beach", listOf("Beach")),
        )
        assertEquals(
            TagNameCheck.Invalid(TagNameError.DUPLICATE),
            TagNamePolicy.validate(" BEACH ", listOf("beach")),
        )
    }

    @Test
    fun `the built-in Private name is always taken`() {
        assertEquals(
            TagNameCheck.Invalid(TagNameError.DUPLICATE),
            TagNamePolicy.validate("private", emptyList()),
        )
    }

    @Test
    fun `composed and decomposed spellings are the same name`() {
        val composed = "Café"
        val decomposed = "Café" // e + combining acute accent
        assertEquals(
            TagNameCheck.Invalid(TagNameError.DUPLICATE),
            TagNamePolicy.validate(decomposed, listOf(composed)),
        )
        assertEquals(
            TagNameCheck.Invalid(TagNameError.DUPLICATE),
            TagNamePolicy.validate(composed, listOf(decomposed)),
        )
    }

    @Test
    fun `the stored name is the composed spelling`() {
        assertEquals(
            TagNameCheck.Valid("Café"),
            TagNamePolicy.validate("Café", emptyList()),
        )
        // Forty letters, each written as two code points.
        assertEquals(
            TagNameCheck.Valid("é".repeat(40)),
            TagNamePolicy.validate("é".repeat(40), emptyList()),
        )
    }

    @Test
    fun `a line break inside a name becomes a space`() {
        assertEquals(
            TagNameCheck.Valid("Beach House"),
            TagNamePolicy.validate("Beach\nHouse", emptyList()),
        )
        assertEquals(
            TagNameCheck.Invalid(TagNameError.DUPLICATE),
            TagNamePolicy.validate("Beach\nHouse", listOf("beach house")),
        )
    }

    @Test
    fun `a name of only control characters is empty`() {
        assertEquals(
            TagNameCheck.Invalid(TagNameError.EMPTY),
            TagNamePolicy.validate("\u0000\n\t\u007F\u0085", emptyList()),
        )
    }

    @Test
    fun `clean composes, turns control characters into spaces and trims`() {
        assertEquals("Caf\u00E9", TagNamePolicy.clean("  Cafe\u0301 "))
        assertEquals("Beach House", TagNamePolicy.clean("\tBeach\nHouse\n"))
        assertEquals("", TagNamePolicy.clean(" \n\t "))
        assertEquals("Beach", TagNamePolicy.clean("Beach"))
    }

    @Test
    fun `similar names are allowed`() {
        assertEquals(
            TagNameCheck.Valid("Beach 2"),
            TagNamePolicy.validate("Beach 2", listOf("Beach")),
        )
    }
}
