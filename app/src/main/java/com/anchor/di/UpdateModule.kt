package com.anchor.di

import com.anchor.data.update.AndroidInstalledBuild
import com.anchor.data.update.ApkInstaller
import com.anchor.data.update.InstalledBuild
import com.anchor.data.update.PackageInstallerApkInstaller
import com.anchor.data.update.UpdateChecker
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Named

/**
 * Where updates come from and how they are installed: the parts of the
 * updater that touch the outside world, kept apart so an integration test
 * can swap just these.
 */
@Module
@InstallIn(SingletonComponent::class)
object UpdateModule {

    @Provides
    @Named(UpdateChecker.RELEASES_URL)
    fun provideLatestReleaseUrl(): String = UpdateChecker.LATEST_URL

    @Provides
    fun provideApkInstaller(impl: PackageInstallerApkInstaller): ApkInstaller = impl

    @Provides
    fun provideInstalledBuild(impl: AndroidInstalledBuild): InstalledBuild = impl
}
