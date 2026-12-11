package com.syes.mgalery.feature.tags

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagCheck
import com.syes.mgalery.domain.model.TagEditResult
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.policy.TagNamePolicy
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
 * carry is removed from all. M3 lists regular tags only; M4 adds private ones while unlocked.
 */
@HiltViewModel(assistedFactory = TagPickerViewModel.Factory::class)
class TagPickerViewModel @AssistedInject constructor(
    @Assisted private val mediaIds: List<Long>,
    observeTags: ObserveTags,
    observeTagCounts: ObserveTagCounts,
    private val createTag: CreateTag,
    private val assignTags: AssignTags,
    private val removeTags: RemoveTags,
) : MviViewModel<State, Intent, Effect>(State(mediaCount = mediaIds.size)) {

    private val query = MutableStateFlow("")

    /** A create in flight: a second tap would only report its own new name as taken. */
    private var creating = false

    init {
        combine(
            observeTags(TagScope.REGULAR),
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
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.QueryChanged -> {
                reduce { copy(query = intent.query, error = null) }
                query.value = intent.query
            }

            // A repeated tap before the counts update repeats the same, idempotent write.
            is Intent.TagClicked -> viewModelScope.launch {
                val tagIds = listOf(intent.row.tag.id)
                if (intent.row.check == TagCheck.ALL) {
                    removeTags(mediaIds, tagIds)
                } else {
                    assignTags(mediaIds, tagIds)
                }
            }

            Intent.CreateClicked -> create()
        }
    }

    private fun create() {
        if (creating) return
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
        fun create(mediaIds: List<Long>): TagPickerViewModel
    }
}
