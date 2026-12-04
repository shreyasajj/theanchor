package com.anchor.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.time.Clock
import javax.inject.Singleton

/**
 * The single source of "now" for the whole app. Every piece of time-window
 * logic takes this as a dependency. A module of its own, so a test of the
 * whole app can swap in a clock it moves without replacing anything else.
 */
@Module
@InstallIn(SingletonComponent::class)
object ClockModule {

    @Provides
    @Singleton
    fun provideClock(): Clock = Clock.systemDefaultZone()
}
