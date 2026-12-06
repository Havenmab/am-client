package com.ljyh.mei.source.lyrics

import com.ljyh.mei.source.apple.web.AppleMusicLyricsSource
import com.ljyh.mei.utils.lyric.LyricSource
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/**
 * Apple Music 官方源以 priority 0 排在前面，amll-ttml-db 作为后备。
 *
 * 再加一个来源：实现 [LyricSource] 后在这里加一个 [IntoSet] 绑定，[LyricRepository] 会按 priority
 * 升序自动尝试。
 */
@Module
@InstallIn(SingletonComponent::class)
object LyricSourceModule {
    @Provides
    @IntoSet
    fun provideAppleMusicLyricsSource(source: AppleMusicLyricsSource): LyricSource = source

    @Provides
    @IntoSet
    fun provideAmllTtmlDbSource(): LyricSource = AmllTtmlDbSource()

    @Provides
    @Singleton
    fun provideLyricParser(): LyricParser = TtmlLyricParser()

    @Provides
    @Singleton
    fun provideLyricRepository(
        sources: Set<@JvmSuppressWildcards LyricSource>,
        cache: LyricTextCache,
        parser: LyricParser,
    ): LyricRepository = LyricRepository(sources, cache, parser)
}
