package com.ljyh.mei

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.map.Mapper
import coil3.request.Options
import coil3.size.pxOrElse
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.gif.AnimatedImageDecoder
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import androidx.datastore.preferences.core.emptyPreferences
import com.ljyh.mei.constants.DefaultImageCacheLimitMb
import com.ljyh.mei.mcp.McpService
import com.ljyh.mei.constants.ImageCacheLimitMbKey
import com.ljyh.mei.utils.dataStore
import com.ljyh.mei.utils.log.FileLoggingTree
import dagger.hilt.android.HiltAndroidApp
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import com.ljyh.mei.utils.network.PreferredEdgeDns
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import kotlin.math.roundToInt
import timber.log.Timber

@HiltAndroidApp
class AppContext : Application(), SingletonImageLoader.Factory {
    @Inject internal lateinit var mcpService: McpService
    private val sourceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var imageCacheLimitMb = DefaultImageCacheLimitMb
    private val imageCacheSettings by lazy {
        sourceScope.async(start = CoroutineStart.LAZY) {
            val preferences = dataStore.data.catch { error ->
                if (error !is IOException) throw error
                emit(emptyPreferences())
            }.first()
            imageCacheLimitMb = preferences[ImageCacheLimitMbKey] ?: DefaultImageCacheLimitMb
        }
    }
    override fun onCreate() {
        // The isolated JavaScript worker must not initialize Hilt, accounts or app storage.
        // Hilt injects from its Application.onCreate(), so this guard precedes super.
        if (android.os.Process.isIsolated()) return
        instance = this
        super.onCreate()
        // Timber owns its trees for the lifetime of this process, across Activity recreation.
        if (BuildConfig.DEBUG) Timber.plant(Timber.DebugTree())
        Timber.plant(FileLoggingTree(applicationContext))
        imageCacheSettings.start()
        mcpService.start()
    }

    companion object {
        @JvmStatic
        lateinit var instance: AppContext

        private const val SLOW_IMAGE_MS = 1_000L
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val headerInterceptor = Interceptor { chain ->
            val newRequest = chain.request().newBuilder()
                .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:137.0) Gecko/20100101 Firefox/137.0")
                .build()
            chain.proceed(newRequest)
        }
        // Only the slow ones are logged: a stalled cover is invisible otherwise, and the log stays readable.
        // The elapsed time is the wait for the response head, which is where a stalled handshake shows.
        val timingInterceptor = Interceptor { chain ->
            val startedAt = System.nanoTime()
            try {
                chain.proceed(chain.request())
            } finally {
                val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
                if (elapsedMs >= SLOW_IMAGE_MS) Timber.tag("ImageNet").d("%s in %dms", chain.request().url.host, elapsedMs)
            }
        }
        val okHttpClient = OkHttpClient.Builder()
            .addInterceptor(headerInterceptor)
            .addInterceptor(timingInterceptor)
            // A node that stalls during the handshake is given a few seconds and then dropped for the next
            // address; the CDN pool is kept alive longer so a good connection is reused across screens.
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(10, 10, TimeUnit.MINUTES))
            .dns(PreferredEdgeDns())
            .build()

        return ImageLoader.Builder(this)
            .crossfade(true)
            .components { add(AppleArtworkSizeMapper) }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(this, 0.1)
                    .build()
            }
            .diskCache {
                newDiskCache()
            }
            .components {
                add(coil3.intercept.Interceptor { chain ->
                    imageCacheSettings.await()
                    chain.proceed()
                })
                add(OkHttpNetworkFetcherFactory(okHttpClient))
                add(AnimatedImageDecoder.Factory())
            }
            .build()
    }

    internal suspend fun hasCachedImage(url: String): Boolean = withContext(Dispatchers.IO) {
        imageCacheSettings.await()
        try {
            SingletonImageLoader.get(this@AppContext).diskCache
                ?.openSnapshot(url)?.use { true } ?: false
        } catch (_: IOException) {
            false
        }
    }

    internal suspend fun clearImageCache() {
        imageCacheSettings.await()
        SingletonImageLoader.get(this).let { loader ->
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
        }
    }

    private fun newDiskCache(): DiskCache = DiskCache.Builder()
        .directory(cacheDir.resolve("image_cache"))
        .maxSizeBytes(imageCacheLimitMb.coerceIn(50, 2048) * 1024L * 1024L)
        .build()
}

