package com.syes.mgalery.testing

import com.syes.mgalery.core.trash.TrashActions
import com.syes.mgalery.domain.repository.TrashRepository
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.trash.CompleteConsent
import com.syes.mgalery.domain.usecase.trash.RequestDeleteForever
import com.syes.mgalery.domain.usecase.trash.RequestEmptyTrash
import com.syes.mgalery.domain.usecase.trash.RequestMoveToTrash
import com.syes.mgalery.domain.usecase.trash.RequestRestore
import com.syes.mgalery.domain.usecase.trash.RequestRestoreAll

fun trashActions(trash: TrashRepository) = TrashActions(
    RequestMoveToTrash(trash),
    RequestRestore(trash),
    RequestRestoreAll(trash, revealedTags()),
    RequestDeleteForever(trash),
    RequestEmptyTrash(trash, revealedTags()),
    CompleteConsent(trash),
)
