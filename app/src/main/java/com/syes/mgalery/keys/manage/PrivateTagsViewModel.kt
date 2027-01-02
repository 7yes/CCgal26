package com.syes.mgalery.keys.manage

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.TagEditResult
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.usecase.tag.CreateTag
import com.syes.mgalery.domain.usecase.tag.DeleteTag
import com.syes.mgalery.domain.usecase.tag.ObservePrivateTagsWithCounts
import com.syes.mgalery.domain.usecase.tag.RenameTag
import com.syes.mgalery.domain.usecase.vault.VaultCoordinator
import com.syes.mgalery.keys.manage.PrivateTagsContract.Dialog
import com.syes.mgalery.keys.manage.PrivateTagsContract.Effect
import com.syes.mgalery.keys.manage.PrivateTagsContract.Intent
import com.syes.mgalery.keys.manage.PrivateTagsContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Spec §3.5 Manage private tags: create, rename and delete (confirmed: photos with only that
 * private tag become visible). The built-in "Private" never gets a dialog. Counts are inclusive.
 */
@HiltViewModel
class PrivateTagsViewModel @Inject constructor(
    observePrivateTagsWithCounts: ObservePrivateTagsWithCounts,
    private val createTag: CreateTag,
    private val renameTag: RenameTag,
    private val deleteTag: DeleteTag,
    private val vault: VaultCoordinator,
) : MviViewModel<State, Intent, Effect>(State()) {

    /** A save in flight: a double tap on Create / Save must not run it twice. */
    private var saving = false

    /**
     * Bumped each time a dialog opens or closes (edits keep it): a save's result applies only to
     * the dialog it started from, not to one the user opened since.
     */
    private var dialogSerial = 0

    init {
        observePrivateTagsWithCounts()
            .onEach { tags -> reduce { copy(loaded = true, tags = tags) } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.CreateClicked -> showDialog(Dialog.Create())

            is Intent.RenameClicked -> if (!intent.tag.isBuiltIn) {
                showDialog(Dialog.Rename(intent.tag, intent.tag.name))
            }

            is Intent.NameChanged -> reduce {
                val edited = when (val open = dialog) {
                    is Dialog.Create -> open.copy(name = intent.name, error = null)
                    is Dialog.Rename -> open.copy(name = intent.name, error = null)
                    else -> open
                }
                copy(dialog = edited)
            }

            Intent.NameConfirmed -> save()

            is Intent.DeleteClicked -> if (!intent.item.tag.isBuiltIn) {
                showDialog(Dialog.Delete(intent.item.tag, intent.item.count))
                countVaultItemsFreed(intent.item.tag.id)
            }

            Intent.DeleteConfirmed -> {
                val delete = currentState.dialog as? Dialog.Delete ?: return
                // The user has not seen what the deletion does to the vault yet.
                if (delete.restoredFromVault == null) return
                showDialog(null)
                // DeleteTag also turns the tag's Show in Veil switch off.
                viewModelScope.launch { deleteTag(delete.tag.id) }
            }

            Intent.DialogDismissed -> showDialog(null)
        }
    }

    /**
     * The confirmation also says how many encrypted items leave the vault with the tag. It fills
     * in a moment after the dialog opens (a query), and only into the dialog it was asked for.
     */
    private fun countVaultItemsFreed(tagId: Long) {
        viewModelScope.launch {
            val freed = vault.restoredByDeleting(tagId)
            reduce {
                val open = dialog
                if (open is Dialog.Delete && open.tag.id == tagId) {
                    copy(dialog = open.copy(restoredFromVault = freed))
                } else {
                    this
                }
            }
        }
    }

    private fun save() {
        val open = currentState.dialog
        if (saving || (open !is Dialog.Create && open !is Dialog.Rename)) return
        saving = true
        val serial = dialogSerial
        viewModelScope.launch {
            try {
                val result = when (open) {
                    is Dialog.Create -> createTag(open.name, isPrivate = true)
                    is Dialog.Rename -> renameTag(open.tag.id, open.name)
                    else -> return@launch
                }
                // Cancelled, or another dialog opened meanwhile: leave it alone.
                if (serial != dialogSerial) return@launch
                when (result) {
                    is TagEditResult.InvalidName ->
                        reduce { copy(dialog = dialog.withError(result.error)) }

                    // Saved, or NotAllowed (deleted meanwhile): nothing left to edit.
                    else -> showDialog(null)
                }
            } finally {
                saving = false
            }
        }
    }

    private fun showDialog(dialog: Dialog?) {
        dialogSerial++
        reduce { copy(dialog = dialog) }
    }

    private fun Dialog?.withError(error: TagNameError): Dialog? = when (this) {
        is Dialog.Create -> copy(error = error)
        is Dialog.Rename -> copy(error = error)
        else -> this
    }
}
