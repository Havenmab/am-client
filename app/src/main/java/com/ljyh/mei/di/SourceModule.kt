package com.ljyh.mei.di

import com.ljyh.mei.source.api.MusicProvider
import com.ljyh.mei.source.apple.AppleMusicBackend
import com.ljyh.mei.source.apple.AppleMusicProvider
import com.ljyh.mei.source.apple.AppleMusicSession
import com.ljyh.mei.source.apple.engine.DecryptingAppleMusicBackend
import com.ljyh.mei.source.apple.engine.NativeAppleMusicSession
import com.ljyh.mei.source.local.LocalProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/**
 * Binds every [MusicProvider] the host ships with. [com.ljyh.mei.source.core.ProviderRegistry] injects the
 * whole set through its Hilt constructor, so a new provider only needs one more [IntoSet] entry here.
 */
@Module
@InstallIn(SingletonComponent::class)
object SourceModule {
    @Provides
    @IntoSet
    fun provideLocalProvider(provider: LocalProvider): MusicProvider = provider

    @Provides
    @IntoSet
    fun provideAppleMusicProvider(provider: AppleMusicProvider): MusicProvider = provider

    /**
     * Phase 3 binding: the real web backend, with playback served by the Cadence engine's decryption.
     * [com.ljyh.mei.source.apple.FakeAppleMusicBackend] stays for tests.
     */
    @Provides
    @Singleton
    fun provideAppleMusicBackend(backend: DecryptingAppleMusicBackend): AppleMusicBackend = backend

    /**
     * Sign-in runs through Apple's StoreServices libraries (the credentials FairPlay needs), so the
     * session is the native one; the backend above reads through the same instance.
     */
    @Provides
    @Singleton
    fun provideAppleMusicSession(session: NativeAppleMusicSession): AppleMusicSession = session
}
