package com.syes.mgalery.domain.repository

import com.syes.mgalery.domain.model.MediaAccess

/** Current permission state; read again on every resume because it changes outside the app. */
interface MediaAccessRepository {
    fun access(): MediaAccess
    fun canManageMedia(): Boolean
}
