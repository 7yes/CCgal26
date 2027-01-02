package com.syes.mgalery.data.vault

class FakeVaultMoveScheduler : VaultMoveScheduler {
    var scheduleCalls = 0
        private set
    var ifPendingCalls = 0
        private set

    override fun schedule() {
        scheduleCalls++
    }

    override suspend fun scheduleIfPending() {
        ifPendingCalls++
    }
}
