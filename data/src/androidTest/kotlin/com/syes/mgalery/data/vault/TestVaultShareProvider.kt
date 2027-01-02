package com.syes.mgalery.data.vault

/**
 * The real provider with its endpoint supplied by the test (the test APK has no Hilt application).
 * Declared in the androidTest manifest under a test authority; production code has no test hook.
 */
class TestVaultShareProvider : VaultShareProvider() {
    override fun endpoint(): VaultShareEndpoint? = testEndpoint

    companion object {
        @Volatile
        var testEndpoint: VaultShareEndpoint? = null
    }
}
