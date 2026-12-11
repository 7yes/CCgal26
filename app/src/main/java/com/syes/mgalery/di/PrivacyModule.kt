package com.syes.mgalery.di

import com.syes.mgalery.core.privacy.BiometricDeviceSecurity
import com.syes.mgalery.core.privacy.DeviceSecurity
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class PrivacyModule {
    @Binds
    abstract fun bindDeviceSecurity(impl: BiometricDeviceSecurity): DeviceSecurity
}
