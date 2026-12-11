package com.syes.mgalery.feature.tags

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.privacy.PrivacyMode
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessages
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagCheck
import com.syes.mgalery.domain.model.TagEditResult
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.policy.TagNamePolicy
import com.syes.mgalery.domain.policy.VisibilityPolicy
import com.syes.mgalery.domain.usecase.privacy.ObserveAnyMediaHidden
import com.syes.mgalery.domain.usecase.privacy.ObservePickerTags
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags
import com.syes.mgalery.domain.usecase.tag.AssignTags
import com.syes.mgalery.domain.usecase.tag.CreateTag
import com.syes.mgalery.domain.usecase.tag.ObserveTagCounts
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.domain.usecase.tag.RemoveTags
import com.syes.mgalery.feature.tags.TagPickerContract.Effect
import com.syes.mgalery.feature.tags.TagPickerContract.Intent
import com.syes.mgalery.feature.tags.TagPickerContract.Row
import com.syes.mgalery.feature.tags.TagPickerContract.State
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tags for 1..n photos (spec §6.3). Every tap applies at once, because the sheet can be dismissed
 * at any moment: a tag some or none of the photos carry goes to all of them, a tag all of them
 * carry is removed from all. In Veil, private tags are listed while unlocked; giving one Veil
 * doesn't reveal hides the photos, says why and closes the sheet (spec §3.4); a lock hiding any of
 * them closes it too, and nothing more is edited. Veil Keys lists every tag. Inline create always
 * makes a regular tag.
 */
@HiltViewModel(assistedFactory = TagPickerViewModel.Factory::class)
class TagPickerViewModel @AssistedInject constructor(
    @Assisted private val mediaIds: List<Long>,
    @Assisted private val mode: PrivacyMode,
    observeTags: ObserveTags,
    observePickerTags: ObservePickerTags,
    observeTagCounts: ObserveTagCounts,
    private val createTag: CreateTag,
    private val assignTags: AssignTags,
    private val removeTags: RemoveTags,
    private val observeRevealedTags: ObserveRevealedTags,
    private val appMessages: AppMessages,
    observeAnyMediaHidden: ObserveAnyMediaHidden,
) : MviViewModel<State, Intent, Effect>(State(mediaCount = mediaIds.size)) {

    private val query = MutableStateFlow("")

    /** A create in flight: a second tap would only report its own new name as taken. */
    private var creating = false

    /**
     * Veil hides one of the photos now (a lock, or a private tag just given): no more edits. In
     * Veil, assumed until the first check says otherwise.
     */
    private var anyHidden = mode == PrivacyMode.VEIL

    private var closed = false

    init {
        val listed = when (mode) {
            PrivacyMode.VEIL -> observePickerTags()
            PrivacyMode.KEYS -> observeTags(TagScope.ALL)
        }
        combine(
            listed,
            observeTagCounts(mediaIds),
            query,
        ) { tags, counts, text -> listing(tags, counts, TagNamePolicy.clean(text)) }
            .onEach { listing ->
                reduce {
                    copy(
                        rows = listing.rows,
                        hasTags = listing.hasTags,
                        newName = listing.newName,
                        loaded = true,
                    )
                }
            }
            .launchIn(viewModelScope)
        if (mode == PrivacyMode.VEIL) {
            observeAnyMediaHidden(mediaIds)
                .onEach { hidden ->
                    anyHidden = hidden
                    if (hidden) close()
                }
                .launchIn(viewModelScope)
        }
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.QueryChanged -> {
                reduce { copy(query = intent.query, error = null) }
                query.value = intent.query
            }

            // A repeated tap before the counts update repeats the same, idempotent write.
            is Intent.TagClicked -> viewModelScope.launch { toggle(intent.row) }

            Intent.CreateClicked -> create()
        }
    }

    private suspend fun toggle(row: Row) {
        if (anyHidden) return
        val tagIds = listOf(row.tag.id)
        if (row.check == TagCheck.ALL) {
            removeTags(mediaIds, tagIds)
            return
        }
        // Decided before writing: it depends on the lock and the selection right now.
        val hides = mode == PrivacyMode.VEIL && row.tag.isPrivate &&
            !VisibilityPolicy.isVisible(setOf(row.tag.id), observeRevealedTags.current())
        assignTags(mediaIds, tagIds)
        if (hides) {
            appMessages.post(AppMessage.HiddenByPrivateTag(row.tag.name))
            close()
        }
    }

    /** Once: the hidden-photos observer and a hiding toggle may both get here. */
    private fun close() {
        if (closed) return
        closed = true
        emit(Effect.Close)
    }

    private fun create() {
        if (creating || anyHidden) return
        // Only the name on offer: nothing to create for an empty text or an existing tag.
        val name = currentState.newName ?: return
        val submitted = currentState.query
        creating = true
        viewModelScope.launch {
            try {
                // Not cancellable: closing the sheet right after the tap must not leave the new
                // tag unassigned.
                val result = withContext(NonCancellable) {
                    createTag(name, isPrivate = false).also { created ->
                        if (created is TagEditResult.Saved) {
                            assignTags(mediaIds, listOf(created.tag.id))
                        }
                    }
                }
                when (result) {
                    // Text typed since the tap stays.
                    is TagEditResult.Saved -> if (currentState.query == submitted) {
                        reduce { copy(query = "", error = null) }
                        query.value = ""
                    }

                    is TagEditResult.InvalidName -> reduce { copy(error = result.error) }

                    TagEditResult.NotAllowed -> Unit
                }
            } finally {
                creating = false
            }
        }
    }

    private fun listing(tags: List<Tag>, counts: Map<Long, Int>, name: String): Listing {
        val rows = tags
            .filter { name.isEmpty() || it.name.contains(name, ignoreCase = true) }
            .map { Row(it, TagCheck.of(counts[it.id] ?: 0, mediaIds.size)) }
        val exists = tags.any { it.name.equals(name, ignoreCase = true) }
        return Listing(
            rows = rows,
            hasTags = tags.isNotEmpty(),
            newName = name.takeIf { it.isNotEmpty() && !exists },
        )
    }

    private data class Listing(val rows: List<Row>, val hasTags: Boolean, val newName: String?)

    @AssistedFactory
    interface Factory {
        fun create(mediaIds: List<Long>, mode: PrivacyMode): TagPickerViewModel
    }
}
