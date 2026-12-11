package com.syes.mgalery.feature.tags

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.TagEditResult
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.usecase.tag.DeleteTag
import com.syes.mgalery.domain.usecase.tag.ObserveTagsWithCounts
import com.syes.mgalery.domain.usecase.tag.RenameTag
import com.syes.mgalery.feature.tags.TagManagerContract.Dialog
import com.syes.mgalery.feature.tags.TagManagerContract.Effect
import com.syes.mgalery.feature.tags.TagManagerContract.Intent
import com.syes.mgalery.feature.tags.TagManagerContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Spec §6.3 Tag manager: regular tags with their visible-photo counts; rename (inline error) and
 * delete (confirmed). Built-in tags never get a dialog (spec §7). Private tags are managed in Veil
 * Keys (M4).
 */
@HiltViewModel
class TagManagerViewModel @Inject constructor(
    observeTagsWithCounts: ObserveTagsWithCounts,
    private val renameTag: RenameTag,
    private val deleteTag: DeleteTag,
) : MviViewModel<State, Intent, Effect>(State()) {

    /** A rename in flight: a double tap on Save must not run it twice. */
    private var renaming = false

    init {
        observeTagsWithCounts(TagScope.REGULAR)
            .onEach { tags -> reduce { copy(loaded = true, tags = tags) } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.RenameClicked -> if (!intent.tag.isBuiltIn) {
                reduce { copy(dialog = Dialog.Rename(intent.tag, intent.tag.name)) }
            }

            is Intent.NameChanged -> reduce {
                val rename = dialog as? Dialog.Rename ?: return@reduce this
                copy(dialog = rename.copy(name = intent.name, error = null))
            }

            Intent.RenameConfirmed -> rename()

            is Intent.DeleteClicked -> if (!intent.item.tag.isBuiltIn) {
                reduce { copy(dialog = Dialog.Delete(intent.item.tag, intent.item.count)) }
            }

            Intent.DeleteConfirmed -> {
                val delete = currentState.dialog as? Dialog.Delete ?: return
                reduce { copy(dialog = null) }
                viewModelScope.launch { deleteTag(delete.tag.id) }
            }

            Intent.DialogDismissed -> reduce { copy(dialog = null) }
        }
    }

    private fun rename() {
        val rename = currentState.dialog as? Dialog.Rename ?: return
        if (renaming) return
        renaming = true
        viewModelScope.launch {
            try {
                when (val result = renameTag(rename.tag.id, rename.name)) {
                    is TagEditResult.InvalidName -> reduce {
                        copy(dialog = (dialog as? Dialog.Rename)?.copy(error = result.error))
                    }

                    // Saved, or NotAllowed (the tag was deleted meanwhile, or is built in):
                    // nothing left to edit.
                    else -> reduce { copy(dialog = null) }
                }
            } finally {
                renaming = false
            }
        }
    }
}
