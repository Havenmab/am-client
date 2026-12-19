package com.ljyh.mei.ui.screen

import com.ljyh.mei.source.api.*
import com.ljyh.mei.ui.screen.source.SourceArtistCatalogScreen
import com.ljyh.mei.ui.screen.source.SourceContentScreen
import com.ljyh.mei.ui.screen.source.SourcePlaylistEditorScreen
import com.ljyh.mei.ui.screen.source.SourcePlaylistPickerScreen
import com.ljyh.mei.ui.screen.source.SourceShelfScreen

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import androidx.compose.ui.platform.LocalContext
import com.ljyh.mei.di.AppDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.net.URLDecoder
import com.ljyh.mei.ui.screen.about.AboutScreen
import com.ljyh.mei.ui.screen.history.HistoryScreen
import com.ljyh.mei.ui.screen.local.LocalMusicScreen
import com.ljyh.mei.ui.screen.local.LocalSongListScreen
import com.ljyh.mei.ui.screen.main.home.HomeHubScreen
import com.ljyh.mei.ui.navigation.LibraryPage
import com.ljyh.mei.ui.screen.main.library.LibraryScreen
import com.ljyh.mei.ui.screen.search.SearchResultScreen
import com.ljyh.mei.ui.screen.setting.AppearanceSettings
import com.ljyh.mei.ui.screen.setting.LiquidGlassSettings
import com.ljyh.mei.ui.screen.artist.ArtistInfoScreen
import com.ljyh.mei.ui.screen.artist.SourceArtistWorksScreen
import com.ljyh.mei.ui.screen.main.findmusic.FindMusicScreen
import com.ljyh.mei.ui.screen.main.radio.RadioScreen
import com.ljyh.mei.ui.screen.setting.ContentsSetting
import com.ljyh.mei.ui.screen.setting.DownloadManageScreen
import com.ljyh.mei.ui.screen.setting.DownloadSetting
import com.ljyh.mei.ui.screen.setting.StorageManagementScreen
import com.ljyh.mei.ui.screen.setting.AppleMusicAccountScreen
import com.ljyh.mei.ui.screen.setting.GeneralSettings
import com.ljyh.mei.ui.screen.setting.LocalMcpSettings
import com.ljyh.mei.ui.screen.setting.PlaySetting
import com.ljyh.mei.ui.screen.setting.AudioQualitySettings
import com.ljyh.mei.ui.screen.setting.EqualizerSettings
import com.ljyh.mei.ui.screen.setting.KaraokeSettingsScreen
import com.ljyh.mei.ui.screen.setting.LyricsSettings
import com.ljyh.mei.ui.screen.setting.SettingScreen
import com.ljyh.mei.ui.screen.log.LogScreen
import com.ljyh.mei.ui.screen.search.SearchLandingScreen


@OptIn(ExperimentalMaterial3Api::class)
fun NavGraphBuilder.navigationBuilder(
    navController: NavHostController,
    scrollBehavior: TopAppBarScrollBehavior,
) {
    composable(Screen.Home.route) {
        HomeHubScreen()
    }

    composable(Screen.Library.route) {
        LibraryScreen()
    }

    composable(
        route = "${Screen.LibraryCategory.route}/{page}",
        arguments = listOf(navArgument("page") { type = NavType.StringType }),
    ) { entry ->
        LibraryPage.entries.firstOrNull { it.name == entry.arguments?.getString("page") }?.let {
            LibraryScreen(category = it)
        }
    }

    sourceScoped(Screen.FindMusic) { providerId ->
        FindMusicScreen(providerId = providerId)
    }

    composable(
        route = "${Screen.PlaylistCategory.route}/{category}/{title}?providerId={providerId}",
        arguments = listOf(
            navArgument("category") { type = NavType.StringType },
            navArgument("title") { type = NavType.StringType },
            navArgument("providerId") { type = NavType.StringType; nullable = true; defaultValue = null },
        ),
    ) {
        val category = it.arguments?.getString("category").orEmpty()
        val title = it.arguments?.getString("title").orEmpty()
        FindMusicScreen(initialCategory = category, titleOverride = title, providerId = it.arguments?.getString("providerId"))
    }

    composable(Screen.Search.route) {
        SearchLandingScreen()
    }

    composable(Screen.Setting.route) {
        SettingScreen()
    }

    composable(Screen.LiquidGlassSettings.route) { LiquidGlassSettings() }
    composable(Screen.AppearanceSettings.route) {
        AppearanceSettings()
    }

    composable(Screen.GeneralSettings.route) {
        GeneralSettings()
    }

    composable(Screen.LocalMcpSettings.route) {
        LocalMcpSettings()
    }

    composable(Screen.LyricsSettings.route) {
        LyricsSettings()
    }

    composable(Screen.ContentSettings.route) {
        ContentsSetting()
    }
    composable(Screen.PlaySettings.route){
        PlaySetting(scrollBehavior)
    }
    composable(Screen.AudioQualitySettings.route) {
        AudioQualitySettings()
    }
    composable(Screen.EqualizerSettings.route) {
        EqualizerSettings()
    }
    composable(Screen.KaraokeSettings.route) {
        KaraokeSettingsScreen()
    }

    composable(Screen.DownloadSettings.route) {
        DownloadSetting(scrollBehavior)
    }

    composable(Screen.StorageManagement.route) {
        StorageManagementScreen()
    }
    composable(Screen.AppleMusicAccount.route) {
        AppleMusicAccountScreen()
    }
    composable("${Screen.SourceContent.route}/{providerId}/{kind}/{contentId}", arguments = listOf(
        navArgument("providerId") { type = NavType.StringType }, navArgument("kind") { type = NavType.StringType },
        navArgument("contentId") { type = NavType.StringType },
    )) { entry ->
        val ref = sourceContentRef(entry.arguments?.getString("providerId").orEmpty(), entry.arguments?.getString("kind").orEmpty(), entry.arguments?.getString("contentId").orEmpty())
        if (ref != null) SourceContentScreen(ref) else MissingSourceContentPage()
    }
    for ((screen, albums) in listOf(Screen.SourceArtistSongs to false, Screen.SourceArtistAlbums to true)) {
        composable("${screen.route}/{providerId}/{artistId}", arguments = listOf(
            navArgument("providerId") { type = NavType.StringType }, navArgument("artistId") { type = NavType.StringType },
        )) { entry ->
            val ref = sourceContentRef(entry.arguments?.getString("providerId").orEmpty(), "artist",
                entry.arguments?.getString("artistId").orEmpty()) as? ArtistRef
            if (ref != null) SourceArtistCatalogScreen(ref, albums) else MissingSourceContentPage()
        }
    }
    composable("${Screen.SourceArtistWorks.route}/{providerId}/{artistId}/{kind}", arguments = listOf(
        navArgument("providerId") { type = NavType.StringType },
        navArgument("artistId") { type = NavType.StringType },
        navArgument("kind") { type = NavType.StringType },
    )) { entry ->
        val ref = sourceContentRef(entry.arguments?.getString("providerId").orEmpty(), "artist",
            entry.arguments?.getString("artistId").orEmpty()) as? ArtistRef
        val kind = entry.arguments?.getString("kind").orEmpty().let { name ->
            ArtistShelfKind.entries.firstOrNull { it.name == name }
        }
        if (ref != null && kind != null) SourceArtistWorksScreen(ref, kind) else MissingSourceContentPage()
    }
    composable("${Screen.SourcePlaylistCreate.route}/{providerId}", arguments = listOf(navArgument("providerId") { type = NavType.StringType })) {
        SourcePlaylistEditorScreen(it.arguments?.getString("providerId").orEmpty())
    }
    composable("${Screen.SourcePlaylistEdit.route}/{providerId}/{playlistId}", arguments = listOf(
        navArgument("providerId") { type = NavType.StringType }, navArgument("playlistId") { type = NavType.StringType },
    )) { SourcePlaylistEditorScreen(it.arguments?.getString("providerId").orEmpty(), it.arguments?.getString("playlistId")) }
    composable(
        route = "${Screen.SourceShelf.route}/{providerId}/{kind}/{sectionId}?categoryId={categoryId}",
        arguments = listOf(
            navArgument("providerId") { type = NavType.StringType },
            navArgument("kind") { type = NavType.StringType },
            navArgument("sectionId") { type = NavType.StringType },
            navArgument("categoryId") { type = NavType.StringType; defaultValue = "" },
        ),
    ) { entry ->
        val kind = FeedKind.entries.firstOrNull { it.name == entry.arguments?.getString("kind") }
        if (kind == null) MissingSourceContentPage() else SourceShelfScreen(
            providerId = entry.arguments?.getString("providerId").orEmpty(),
            kind = kind,
            categoryId = entry.arguments?.getString("categoryId").orEmpty().takeIf(String::isNotBlank),
            sectionId = entry.arguments?.getString("sectionId").orEmpty(),
        )
    }
    composable("${Screen.SourcePlaylistPicker.route}/{track}", arguments = listOf(navArgument("track") { type = NavType.StringType })) {
        val ref = TrackRefCodec.decode(it.arguments?.getString("track").orEmpty())
        if (ref != null) SourcePlaylistPickerScreen(ref) else MissingSourceContentPage()
    }

    composable(Screen.DownloadManage.route) {
        DownloadManageScreen()
    }

    composable(Screen.LocalMusic.route) {
        LocalMusicScreen(scrollBehavior)
    }

    composable(
        route = "${Screen.LocalSongList.route}/{type}/{name}",
        arguments = listOf(
            navArgument("type") { type = NavType.StringType },
            navArgument("name") { type = NavType.StringType }
        )
    ) {
        val type = it.arguments?.getString("type") ?: "all"
        val name = it.arguments?.getString("name") ?: ""
        val context = LocalContext.current

        val filterValue: String
        val title: String

        when (type) {
            "folder" -> {
                filterValue = URLDecoder.decode(name, "UTF-8")
                title = filterValue.substringAfterLast('/').ifEmpty { filterValue.substringAfterLast(":") }
            }
            "artist" -> {
                filterValue = name
                title = name
            }
            "album" -> {
                filterValue = name
                title = name
            }
            else -> {
                filterValue = name
                title = "全部歌曲"
            }
        }

        LocalSongListScreen(
            filterType = when (type) {
                "folder" -> "folder"
                else -> type
            },
            filterValue = filterValue,
            title = title,
            scrollBehavior = scrollBehavior
        )
    }

    composable(Screen.About.route) {
        AboutScreen()
    }
    composable(Screen.Log.route) {
        LogScreen()
    }
    composable(
        route = "${Screen.SearchResult.route}/{query}/{type}",
        arguments = listOf(
            navArgument("query") {
                type = NavType.StringType
            }
            ,
            navArgument("type") {
                type = NavType.IntType
            }
        ),
    ) {
        SearchResultScreen(
            query = android.net.Uri.decode(it.arguments!!.getString("query")!!),
            type= it.arguments!!.getInt("type"),
        )
    }
    composable(
        route = "${Screen.PlayList.route}/{id}",
        arguments = listOf(
            navArgument("id") {
                type = NavType.LongType
            }
        )
    ) {
        SourceContentScreen(PlaylistRef(onlineProviderId(it.arguments), it.arguments!!.getLong("id").toString()))
    }


    composable(
        route = "${Screen.Album.route}/{id}",
        arguments = listOf(
            navArgument("id") {
                type = NavType.LongType
            }
        )
    ) {
        SourceContentScreen(AlbumRef(onlineProviderId(it.arguments), it.arguments!!.getLong("id").toString()))
    }

    composable(
        route = "${Screen.Artist.route}/{id}",
        arguments = listOf(
            navArgument("id") {
                type = NavType.StringType
            }
        )
    ) {
        SourceContentScreen(ArtistRef(onlineProviderId(it.arguments), it.arguments!!.getString("id")!!))
    }

    composable(
        route = "${Screen.ArtistInfo.route}/{id}?providerId={providerId}",
        arguments = listOf(navArgument("id") { type = NavType.StringType },
            navArgument("providerId") { type = NavType.StringType; defaultValue = DEFAULT_ONLINE_PROVIDER }),
    ) {
        ArtistInfoScreen(id = it.arguments!!.getString("id")!!,
            providerId = it.arguments?.getString("providerId") ?: DEFAULT_ONLINE_PROVIDER)
    }

    composable(
        route = "${Screen.ArtistSongs.route}/{id}",
        arguments = listOf(navArgument("id") { type = NavType.StringType }),
    ) {
        SourceArtistCatalogScreen(
            ArtistRef(onlineProviderId(it.arguments), it.arguments!!.getString("id")!!),
            albums = false,
        )
    }

    composable(
        route = "${Screen.ArtistAlbums.route}/{id}",
        arguments = listOf(navArgument("id") { type = NavType.StringType }),
    ) {
        SourceArtistCatalogScreen(
            ArtistRef(onlineProviderId(it.arguments), it.arguments!!.getString("id")!!),
            albums = true,
        )
    }

    sourceScoped(Screen.History) {
        HistoryScreen()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun navigationEntry(
    route: String,
    scrollBehavior: TopAppBarScrollBehavior,
    isNavigationTab: Boolean = false,
) {
    val path = route.substringBefore('?')
    when {
        path == Screen.Home.route -> HomeHubScreen()
        path == Screen.Library.route -> LibraryScreen(
            isNavigationTab = isNavigationTab,
        )
        path.startsWith("${Screen.LibraryCategory.route}/") -> {
            LibraryPage.entries.firstOrNull {
                it.name == path.substringAfter("${Screen.LibraryCategory.route}/")
            }?.let { LibraryScreen(category = it) }
        }
        path == Screen.FindMusic.route -> FindMusicScreen(isNavigationTab = isNavigationTab, providerId = sourceFeatureRouteProvider(route))
        path == Screen.Radio.route -> RadioScreen(
            isNavigationTab = isNavigationTab,
            providerId = sourceFeatureRouteProvider(route),
        )
        path.startsWith("${Screen.PlaylistCategory.route}/") -> {
            val arguments = path.substringAfter("${Screen.PlaylistCategory.route}/")
                .split('/', limit = 2)
            if (arguments.size == 2) {
                val category = URLDecoder.decode(arguments[0], "UTF-8")
                val title = URLDecoder.decode(arguments[1], "UTF-8")
                FindMusicScreen(initialCategory = category, titleOverride = title, providerId = sourceFeatureRouteProvider(route))
            }
        }
        path == Screen.Search.route -> {
            val navigator = com.ljyh.mei.ui.local.LocalNavController.current
            SearchLandingScreen(onNavigateBack = if (isNavigationTab) null else ({ navigator.navigateUp() }))
        }
        path == Screen.Setting.route -> SettingScreen()
        path == Screen.LiquidGlassSettings.route -> LiquidGlassSettings()
        path == Screen.AppearanceSettings.route -> AppearanceSettings()
        path == Screen.GeneralSettings.route -> GeneralSettings()
        path == Screen.LocalMcpSettings.route -> LocalMcpSettings()
        path == Screen.LyricsSettings.route -> LyricsSettings()
        path == Screen.ContentSettings.route -> ContentsSetting()
        path == Screen.PlaySettings.route -> PlaySetting(scrollBehavior)
        path == Screen.AudioQualitySettings.route -> AudioQualitySettings()
        path == Screen.EqualizerSettings.route -> EqualizerSettings()
        path == Screen.KaraokeSettings.route -> KaraokeSettingsScreen()
        path == Screen.DownloadSettings.route -> DownloadSetting(scrollBehavior)
        path == Screen.StorageManagement.route -> StorageManagementScreen()
        path == Screen.AppleMusicAccount.route -> AppleMusicAccountScreen()
        path.startsWith("${Screen.SourceContent.route}/") -> {
            val parts = path.substringAfter("${Screen.SourceContent.route}/").split('/')
            val ref = if (parts.size == 3) sourceContentRef(android.net.Uri.decode(parts[0]), parts[1], android.net.Uri.decode(parts[2])) else null
            if (ref != null) SourceContentScreen(ref) else MissingSourceContentPage()
        }
        path.startsWith("${Screen.SourceArtistSongs.route}/") || path.startsWith("${Screen.SourceArtistAlbums.route}/") -> {
            val albums = path.startsWith("${Screen.SourceArtistAlbums.route}/")
            val prefix = if (albums) Screen.SourceArtistAlbums.route else Screen.SourceArtistSongs.route
            val parts = path.substringAfter("$prefix/").split('/')
            val ref = if (parts.size == 2) sourceContentRef(android.net.Uri.decode(parts[0]), "artist",
                android.net.Uri.decode(parts[1])) as? ArtistRef else null
            if (ref != null) SourceArtistCatalogScreen(ref, albums) else MissingSourceContentPage()
        }
        path.startsWith("${Screen.SourceArtistWorks.route}/") -> {
            val parts = path.substringAfter("${Screen.SourceArtistWorks.route}/").split('/')
            val ref = if (parts.size >= 2) sourceContentRef(android.net.Uri.decode(parts[0]), "artist",
                android.net.Uri.decode(parts[1])) as? ArtistRef else null
            val kind = parts.getOrNull(2)?.let { name -> ArtistShelfKind.entries.firstOrNull { it.name == name } }
            if (ref != null && kind != null) SourceArtistWorksScreen(ref, kind) else MissingSourceContentPage()
        }
        path.startsWith("${Screen.SourcePlaylistCreate.route}/") -> SourcePlaylistEditorScreen(android.net.Uri.decode(path.substringAfter("${Screen.SourcePlaylistCreate.route}/")))
        path.startsWith("${Screen.SourcePlaylistEdit.route}/") -> {
            val parts = path.substringAfter("${Screen.SourcePlaylistEdit.route}/").split('/')
            if (parts.size == 2) SourcePlaylistEditorScreen(android.net.Uri.decode(parts[0]), android.net.Uri.decode(parts[1])) else MissingSourceContentPage()
        }
        path.startsWith("${Screen.SourceShelf.route}/") -> {
            val parts = path.substringAfter("${Screen.SourceShelf.route}/").split('/')
            val kind = parts.getOrNull(1)?.let { name -> FeedKind.entries.firstOrNull { it.name == name } }
            val categoryId = route.substringAfter("categoryId=", "").substringBefore('&')
                .takeIf(String::isNotBlank)?.let { android.net.Uri.decode(it) }
            if (parts.size == 3 && kind != null) SourceShelfScreen(
                providerId = android.net.Uri.decode(parts[0]),
                kind = kind,
                categoryId = categoryId,
                sectionId = android.net.Uri.decode(parts[2]),
            ) else MissingSourceContentPage()
        }
        path.startsWith("${Screen.SourcePlaylistPicker.route}/") -> {
            val ref = TrackRefCodec.decode(android.net.Uri.decode(path.substringAfter("${Screen.SourcePlaylistPicker.route}/")))
            if (ref != null) SourcePlaylistPickerScreen(ref) else MissingSourceContentPage()
        }
        path == Screen.DownloadManage.route -> DownloadManageScreen(
            isNavigationTab = isNavigationTab,
        )
        path == Screen.LocalMusic.route -> LocalMusicScreen(scrollBehavior)
        path == Screen.About.route -> AboutScreen()
        path == Screen.Log.route -> LogScreen()
        path == Screen.History.route -> HistoryScreen(isNavigationTab = isNavigationTab)
        path.startsWith("${Screen.LocalSongList.route}/") -> {
            val args = path.substringAfter("${Screen.LocalSongList.route}/").split('/', limit = 2)
            if (args.size == 2) {
                val type = args[0]
                val name = args[1]
                val filterValue: String
                val title: String
                when (type) {
                    "folder" -> {
                        filterValue = URLDecoder.decode(name, "UTF-8")
                        title = filterValue.substringAfterLast('/').ifEmpty {
                            filterValue.substringAfterLast(":")
                        }
                    }
                    "artist", "album" -> {
                        val decoded = android.net.Uri.decode(name)
                        filterValue = decoded
                        title = decoded
                    }
                    else -> {
                        filterValue = name
                        title = stringResource(com.ljyh.mei.R.string.local_music_all_songs)
                    }
                }
                LocalSongListScreen(
                    filterType = if (type == "folder") "folder" else type,
                    filterValue = filterValue,
                    title = title,
                    scrollBehavior = scrollBehavior,
                )
            }
        }
        path.startsWith("${Screen.SearchResult.route}/") -> {
            val args = path.substringAfter("${Screen.SearchResult.route}/").split('/', limit = 2)
            if (args.size == 2) {
                SearchResultScreen(
                    query = android.net.Uri.decode(args[0]),
                    type = args[1].toIntOrNull() ?: 1,
                )
            }
        }
        path.startsWith("${Screen.PlayList.route}/") -> {
            path.substringAfter("${Screen.PlayList.route}/").toLongOrNull()
                ?.let { SourceContentScreen(PlaylistRef(onlineProviderId(route), it.toString())) }
        }
        path.startsWith("${Screen.Album.route}/") -> {
            path.substringAfter("${Screen.Album.route}/").toLongOrNull()
                ?.let { SourceContentScreen(AlbumRef(onlineProviderId(route), it.toString())) }
        }
        path.startsWith("${Screen.ArtistInfo.route}/") -> {
            ArtistInfoScreen(id = URLDecoder.decode(path.substringAfter("${Screen.ArtistInfo.route}/"), "UTF-8"),
                providerId = onlineProviderId(route))
        }
        path.startsWith("${Screen.ArtistSongs.route}/") -> {
            SourceArtistCatalogScreen(
                ArtistRef(onlineProviderId(route), path.substringAfter("${Screen.ArtistSongs.route}/")),
                albums = false,
            )
        }
        path.startsWith("${Screen.ArtistAlbums.route}/") -> {
            SourceArtistCatalogScreen(
                ArtistRef(onlineProviderId(route), path.substringAfter("${Screen.ArtistAlbums.route}/")),
                albums = true,
            )
        }
        path.startsWith("${Screen.Artist.route}/") -> {
            path.substringAfter("${Screen.Artist.route}/")
                .let { SourceContentScreen(ArtistRef(onlineProviderId(route), it)) }
        }
        else -> error("Unknown Mei navigation path: $path")
    }
}

internal fun sourceContentRef(providerId: String, kind: String, id: String): ContentRef? = runCatching {
    when (kind) {
        "track" -> TrackRef(providerId, id)
        "album" -> AlbumRef(providerId, id)
        "artist" -> ArtistRef(providerId, id)
        "playlist" -> PlaylistRef(providerId, id)
        else -> null
    }
}.getOrNull()

private fun sourceFeatureRouteProvider(route: String): String? = runCatching {
    android.net.Uri.parse("meilox://feature/$route").getQueryParameter("providerId")?.takeIf(String::isNotBlank)
}.getOrNull()

// Legacy playlists, albums and artists keep their numeric-id routes; Apple Music is the only online catalog.
private const val DEFAULT_ONLINE_PROVIDER = ProviderIds.APPLE_MUSIC

private fun onlineProviderId(arguments: android.os.Bundle?): String =
    arguments?.getString("providerId")?.takeIf(String::isNotBlank) ?: DEFAULT_ONLINE_PROVIDER

private fun onlineProviderId(route: String): String = sourceFeatureRouteProvider(route) ?: DEFAULT_ONLINE_PROVIDER

@Composable
private fun MissingSourceContentPage() {
    val nav = com.ljyh.mei.ui.local.LocalNavController.current
    com.ljyh.mei.ui.navigation.MeiloXPinnedListPage("内容不可用", onNavigateBack = nav::navigateUp) {
        item { io.github.neoruaa.glasmio.ui.GlasmioGroupedList {
            io.github.neoruaa.glasmio.ui.GlasmioListRow("来源或内容不存在", showDisclosure = false)
        } }
    }
}

private fun NavGraphBuilder.sourceScoped(screen: Screen, content: @Composable (String?) -> Unit) {
    composable("${screen.route}?providerId={providerId}", arguments = listOf(
        navArgument("providerId") { type = NavType.StringType; nullable = true; defaultValue = null },
    )) { content(it.arguments?.getString("providerId")) }
}
