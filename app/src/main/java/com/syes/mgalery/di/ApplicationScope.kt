package com.syes.mgalery.di

import javax.inject.Qualifier

/** Process-wide scope for work that must outlive any screen (sync, auto-empty bookkeeping). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope
