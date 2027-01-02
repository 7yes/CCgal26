package com.syes.mgalery.di

import com.syes.mgalery.core.privacy.BiometricDeviceSecurity
import com.syes.mgalery.core.privacy.DeviceSecurity
import com.syes.mgalery.core.vault.VaultAccess
import com.syes.mgalery.data.vault.VaultGate
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class PrivacyModule {
    @Binds
    abstract fun bindDeviceSecurity(impl: BiometricDeviceSecurity): DeviceSecurity

    /** The only [VaultGate] binding: `:data` deliberately has none, so a missing one fails the build. */
    @Binds
    abstract fun bindVaultGate(impl: VaultAccess): VaultGate
}
