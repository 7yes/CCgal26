package com.syes.mgalery.domain.repository

/** When the app last left the foreground (spec §5.3 `leftAt`, epoch millis). */
interface AutoEmptyRepository {
    suspend fun leftAt(): Long?

    suspend fun setLeftAt(epochMillis: Long)

    suspend fun clearLeftAt()
}
