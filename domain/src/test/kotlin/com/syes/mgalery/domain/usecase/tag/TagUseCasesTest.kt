package com.syes.mgalery.domain.usecase.tag

import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagEditResult
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.repository.TagRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.FakeVaultRepository
import com.syes.mgalery.domain.usecase.vault.VaultCoordinator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TagUseCasesTest {

    private val tags = FakeTagRepository()
    private val selection = FakeRevealSelectionRepository()
    private val vault = FakeVaultRepository()
    private val coordinator = VaultCoordinator(vault, tags)
    private val assignTags = AssignTags(tags, coordinator)
    private val removeTags = RemoveTags(tags, coordinator)
    private val deleteTag = DeleteTag(tags, selection, coordinator)

    @Test
    fun `create trims the name and stores a regular tag`() = runTest {
        val result = CreateTag(tags, selection)("  Beach ", isPrivate = false)

        val saved = (result as TagEditResult.Saved).tag
        assertEquals("Beach", saved.name)
        assertFalse(saved.isPrivate)
        assertEquals(listOf(saved), tags.tags(TagScope.REGULAR).first())
    }

    @Test
    fun `a new private tag starts hidden even if a restored selection had its ID`() = runTest {
        // The selection is backed up but the database isn't: a reused ID must not be revealed.
        val nextId = tags.add("Old", isPrivate = true).id + 1
        selection.state.value = setOf(nextId, Tag.PRIVATE_ID)

        val result = CreateTag(tags, selection)("Ana", isPrivate = true)

        assertEquals(nextId, (result as TagEditResult.Saved).tag.id)
        assertEquals(setOf(Tag.PRIVATE_ID), selection.state.value)
    }

    @Test
    fun `create refuses a name any tag uses, private ones included`() = runTest {
        tags.add("Ana", isPrivate = true)

        assertEquals(
            TagEditResult.InvalidName(TagNameError.DUPLICATE),
            CreateTag(tags, selection)("ana", isPrivate = false),
        )
        assertEquals(
            TagEditResult.InvalidName(TagNameError.DUPLICATE),
            CreateTag(tags, selection)("PRIVATE", isPrivate = false),
        )
    }

    @Test
    fun `create refuses empty and too long names`() = runTest {
        assertEquals(
            TagEditResult.InvalidName(TagNameError.EMPTY),
            CreateTag(tags, selection)("  ", isPrivate = false),
        )
        assertEquals(
            TagEditResult.InvalidName(TagNameError.TOO_LONG),
            CreateTag(tags, selection)("a".repeat(41), isPrivate = false),
        )
    }

    @Test
    fun `create reports a lost race as a duplicate`() = runTest {
        val racing = object : TagRepository by tags {
            override suspend fun create(name: String, isPrivate: Boolean): Tag? = null
        }

        assertEquals(
            TagEditResult.InvalidName(TagNameError.DUPLICATE),
            CreateTag(racing, selection)("Beach", isPrivate = false),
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
        assertFalse(deleteTag(Tag.PRIVATE_ID))
        assertEquals(listOf(FakeTagRepository.PRIVATE_TAG), tags.tags(TagScope.ALL).first())
    }

    @Test
    fun `a gone tag can't be renamed`() = runTest {
        assertEquals(TagEditResult.NotAllowed, RenameTag(tags)(99, "Beach"))
    }

    @Test
    fun `deleting a tag removes it from its pictures`() = runTest {
        val beach = tags.add("Beach")
        assignTags(listOf(1L, 2L), listOf(beach.id))

        assertTrue(deleteTag(beach.id))

        assertEquals(emptySet<Pair<Long, Long>>(), tags.assignments.value)
    }

    @Test
    fun `assign and remove change every listed picture`() = runTest {
        val beach = tags.add("Beach")

        assignTags(listOf(1L, 2L), listOf(beach.id))
        assertEquals(mapOf(beach.id to 2), ObserveTagCounts(tags)(listOf(1L, 2L)).first())

        removeTags(listOf(2L), listOf(beach.id))
        assertEquals(mapOf(beach.id to 1), ObserveTagCounts(tags)(listOf(1L, 2L)).first())
    }

    @Test
    fun `deleting a private tag removes it from the reveal selection`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        val house = tags.add("House", isPrivate = true)
        selection.state.value = setOf(ana.id, house.id)

        assertTrue(deleteTag(ana.id))

        assertEquals(setOf(house.id), selection.state.value)
    }

    @Test
    fun `a refused delete leaves the selection alone`() = runTest {
        selection.state.value = setOf(Tag.PRIVATE_ID)

        assertFalse(deleteTag(Tag.PRIVATE_ID))

        assertEquals(setOf(Tag.PRIVATE_ID), selection.state.value)
    }
}
