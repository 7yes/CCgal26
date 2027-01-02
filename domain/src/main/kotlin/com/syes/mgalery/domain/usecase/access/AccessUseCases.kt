package com.syes.mgalery.domain.usecase.access

import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.repository.MediaAccessRepository
import javax.inject.Inject

class GetMediaAccess @Inject constructor(private val repository: MediaAccessRepository) {
    operator fun invoke(): MediaAccess = repository.access()
}

class CanManageMedia @Inject constructor(private val repository: MediaAccessRepository) {
    operator fun invoke(): Boolean = repository.canManageMedia()
}
