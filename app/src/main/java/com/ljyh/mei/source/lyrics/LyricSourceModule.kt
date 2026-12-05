package com.ljyh.mei.source.lyrics

import com.ljyh.mei.utils.lyric.LyricSource
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/**
 * 默认只注册 amll-ttml-db。
 *
 * Apple Music 官方源由使用者自己实现并以 priority 0 注册：实现 [LyricSource] 后在这里再加一个
 * [IntoSet] 绑定，[LyricRepository] 会按 priority 升序自动尝试。
 */
@Module
@InstallIn(SingletonComponent::class)
object LyricSourceModule {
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
