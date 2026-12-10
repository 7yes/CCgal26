package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.repository.MediaAccessRepository

class FakeMediaAccessRepository(
    var current: MediaAccess = MediaAccess.FULL,
    var canManage: Boolean = false,
) : MediaAccessRepository {
    override fun access(): MediaAccess = current
    override fun canManageMedia(): Boolean = canManage
}
