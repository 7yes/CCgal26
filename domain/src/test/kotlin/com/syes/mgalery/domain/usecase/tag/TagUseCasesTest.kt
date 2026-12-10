package com.syes.mgalery.domain.usecase.tag

import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagEditResult
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.repository.TagRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TagUseCasesTest {

    private val tags = FakeTagRepository()

    @Test
    fun `create trims the name and stores a regular tag`() = runTest {
        val result = CreateTag(tags)("  Beach ", isPrivate = false)

        val saved = (result as TagEditResult.Saved).tag
        assertEquals("Beach", saved.name)
        assertFalse(saved.isPrivate)
        assertEquals(listOf(saved), tags.tags(TagScope.REGULAR).first())
    }

    @Test
    fun `create refuses a name any tag uses, private ones included`() = runTest {
        tags.add("Ana", isPrivate = true)

        assertEquals(
            TagEditResult.InvalidName(TagNameError.DUPLICATE),
            CreateTag(tags)("ana", isPrivate = false),
        )
        assertEquals(
            TagEditResult.InvalidName(TagNameError.DUPLICATE),
            CreateTag(tags)("PRIVATE", isPrivate = false),
        )
    }

    @Test
    fun `create refuses empty and too long names`() = runTest {
        assertEquals(
            TagEditResult.InvalidName(TagNameError.EMPTY),
            CreateTag(tags)("  ", isPrivate = false),
        )
        assertEquals(
            TagEditResult.InvalidName(TagNameError.TOO_LONG),
            CreateTag(tags)("a".repeat(41), isPrivate = false),
        )
    }

    @Test
    fun `create reports a lost race as a duplicate`() = runTest {
        val racing = object : TagRepository by tags {
            override suspend fun create(name: String, isPrivate: Boolean): Tag? = null
        }

        assertEquals(
            TagEditResult.InvalidName(TagNameError.DUPLICATE),
            CreateTag(racing)("Beach", isPrivate = false),
        )
    }

    @Test
    fun `rename may change only the case`() = runTest {
        val beach = tags.add("beach")

        assertEquals(
            TagEditResult.Saved(beach.copy(name = "Beach")),
            RenameTag(tags)(beach.id, " Beach"),
        )
    }

    @Test
    fun `rename refuses another tag's name`() = runTest {
        val beach = tags.add("Beach")
        tags.add("City")

        assertEquals(
            TagEditResult.InvalidName(TagNameError.DUPLICATE),
            RenameTag(tags)(beach.id, "city"),
        )
    }

    @Test
    fun `rename reports a lost race as a duplicate`() = runTest {
        val beach = tags.add("Beach")
        val racing = object : TagRepository by tags {
            // Another tag took the name since the check: the unique index refuses this one.
            override suspend fun rename(tagId: Long, name: String): Boolean = false
        }

        assertEquals(
            TagEditResult.InvalidName(TagNameError.DUPLICATE),
            RenameTag(racing)(beach.id, "Sea"),
        )
    }

    @Test
    fun `renaming a tag deleted meanwhile is not a duplicate`() = runTest {
        val beach = tags.add("Beach")
        val racing = object : TagRepository by tags {
            // The tag is deleted between the check and the write: nothing is renamed.
            override suspend fun rename(tagId: Long, name: String): Boolean {
                tags.delete(tagId)
                return tags.rename(tagId, name)
            }
        }

        assertEquals(TagEditResult.NotAllowed, RenameTag(racing)(beach.id, "Sea"))
    }

    @Test
    fun `the built-in Private tag can't be renamed or deleted`() = runTest {
        assertEquals(TagEditResult.NotAllowed, RenameTag(tags)(Tag.PRIVATE_ID, "Secret"))
        assertFalse(DeleteTag(tags)(Tag.PRIVATE_ID))
        assertEquals(listOf(FakeTagRepository.PRIVATE_TAG), tags.tags(TagScope.ALL).first())
    }

    @Test
    fun `a gone tag can't be renamed`() = runTest {
        assertEquals(TagEditResult.NotAllowed, RenameTag(tags)(99, "Beach"))
    }

    @Test
    fun `deleting a tag removes it from its pictures`() = runTest {
        val beach = tags.add("Beach")
        AssignTags(tags)(listOf(1L, 2L), listOf(beach.id))

        assertTrue(DeleteTag(tags)(beach.id))

        assertEquals(emptySet<Pair<Long, Long>>(), tags.assignments.value)
    }

    @Test
    fun `assign and remove change every listed picture`() = runTest {
        val beach = tags.add("Beach")

        AssignTags(tags)(listOf(1L, 2L), listOf(beach.id))
        assertEquals(mapOf(beach.id to 2), ObserveTagCounts(tags)(listOf(1L, 2L)).first())

        RemoveTags(tags)(listOf(2L), listOf(beach.id))
        assertEquals(mapOf(beach.id to 1), ObserveTagCounts(tags)(listOf(1L, 2L)).first())
    }
}
