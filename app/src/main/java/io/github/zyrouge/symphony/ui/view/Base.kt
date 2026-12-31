package io.github.zyrouge.symphony.ui.view

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import io.github.zyrouge.symphony.MainActivity
import io.github.zyrouge.symphony.Symphony
import io.github.zyrouge.symphony.ui.helpers.ScaleTransition
import io.github.zyrouge.symphony.ui.helpers.SlideTransition
import io.github.zyrouge.symphony.ui.helpers.ViewContext
import io.github.zyrouge.symphony.ui.theme.SymphonyTheme
import io.github.zyrouge.symphony.ui.view.settings.AppearanceSettingsView
import io.github.zyrouge.symphony.ui.view.settings.AppearanceSettingsViewRoute
import io.github.zyrouge.symphony.ui.view.settings.GrooveSettingsView
import io.github.zyrouge.symphony.ui.view.settings.GrooveSettingsViewRoute
import io.github.zyrouge.symphony.ui.view.settings.HomePageSettingsView
import io.github.zyrouge.symphony.ui.view.settings.HomePageSettingsViewRoute
import io.github.zyrouge.symphony.ui.view.settings.MdxTestModel
import io.github.zyrouge.symphony.ui.view.settings.MdxTestView
import io.github.zyrouge.symphony.ui.view.settings.MdxTestViewRoute
import io.github.zyrouge.symphony.ui.view.settings.MiniPlayerSettingsView
import io.github.zyrouge.symphony.ui.view.settings.MiniPlayerSettingsViewRoute
import io.github.zyrouge.symphony.ui.view.settings.NowPlayingSettingsView
import io.github.zyrouge.symphony.ui.view.settings.NowPlayingSettingsViewRoute
import io.github.zyrouge.symphony.ui.view.settings.PlayerSettingsView
import io.github.zyrouge.symphony.ui.view.settings.PlayerSettingsViewRoute
import io.github.zyrouge.symphony.ui.view.settings.SemanticSearchSettingsView
import io.github.zyrouge.symphony.ui.view.settings.SemanticSearchSettingsViewRoute
import io.github.zyrouge.symphony.ui.view.spotizer.DownloadQueueView
import io.github.zyrouge.symphony.ui.view.spotizer.OnlineAlbumView
import io.github.zyrouge.symphony.ui.view.spotizer.OnlineAlbumViewRoute
import io.github.zyrouge.symphony.ui.view.spotizer.OnlineArtistView
import io.github.zyrouge.symphony.ui.view.spotizer.OnlineArtistViewRoute
import io.github.zyrouge.symphony.ui.view.spotizer.SpotizerDownloadsViewRoute
import io.github.zyrouge.symphony.ui.view.spotizer.SpotizerSettingsView
import io.github.zyrouge.symphony.ui.view.spotizer.SpotizerSettingsViewRoute
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.serializer

@Composable
fun BaseView(symphony: Symphony, activity: MainActivity) {
    val navController = rememberNavController()
    val context = remember {
        ViewContext(
            symphony = symphony,
            activity = activity,
            navController = navController,
        )
    }

    SymphonyTheme(context) {
        Surface(color = MaterialTheme.colorScheme.background) {
            NavHost(
                navController = navController,
                startDestination = HomeViewRoute,
            ) {
                baseComposable<io.github.zyrouge.symphony.ui.view.mood.MoodSessionsRoute> {
                    io.github.zyrouge.symphony.ui.view.mood.MoodSessionsView(context)
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.companion.SongCompanionRoute> {
                    io.github.zyrouge.symphony.ui.view.companion.SongCompanionView(context, it.toRoute())
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.companion.CompanionSettingsRoute> {
                    io.github.zyrouge.symphony.ui.view.companion.CompanionSettingsView(context)
                }
                baseComposable<HomeViewRoute> {
                    HomeView(context)
                }
                baseComposable<NowPlayingViewRoute> {
                    NowPlayingView(context)
                }
                baseComposable<QueueViewRoute> {
                    QueueView(context)
                }
                baseComposable<ArtistViewRoute> {
                    ArtistView(context, it.toRoute())
                }
                baseComposable<AlbumViewRoute> {
                    AlbumView(context, it.toRoute())
                }
                baseComposable<SearchViewRoute> {
                    SearchView(context, it.toRoute())
                }
                baseComposable<AlbumArtistViewRoute> {
                    AlbumArtistView(context, it.toRoute())
                }
                baseComposable<GenreViewRoute> {
                    GenreView(context, it.toRoute())
                }
                baseComposable<PlaylistViewRoute> {
                    PlaylistView(context, it.toRoute())
                }
                baseComposable<LyricsViewRoute> {
                    LyricsView(context)
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.settings.DiagnosticsSettingsRoute> {
                    io.github.zyrouge.symphony.ui.view.settings.DiagnosticsSettingsView(context)
                }
                baseComposable<SettingsViewRoute> {
                    SettingsView(context, it.toRoute())
                }
                baseComposable<AppearanceSettingsViewRoute> {
                    AppearanceSettingsView(context)
                }
                baseComposable<GrooveSettingsViewRoute> {
                    GrooveSettingsView(context, it.toRoute())
                }
                baseComposable<HomePageSettingsViewRoute> {
                    HomePageSettingsView(context)
                }
                baseComposable<MiniPlayerSettingsViewRoute> {
                    MiniPlayerSettingsView(context)
                }
                baseComposable<NowPlayingSettingsViewRoute> {
                    NowPlayingSettingsView(context)
                }
                baseComposable<PlayerSettingsViewRoute> {
                    PlayerSettingsView(context)
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.settings.LyricsSettingsViewRoute> {
                    io.github.zyrouge.symphony.ui.view.settings.LyricsSettingsView(context, it.toRoute())
                }
                baseComposable<MdxTestViewRoute> { entry ->
                    val model = remember(entry) { ViewModelProvider(entry)[MdxTestModel::class.java] }
                    MdxTestView(context, model)
                }
                baseComposable<SemanticSearchSettingsViewRoute> {
                    SemanticSearchSettingsView(context)
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.settings.IndexSongsSettingsRoute> {
                    io.github.zyrouge.symphony.ui.view.settings.IndexSongsSettingsView(context)
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.settings.DuplicateSongsSettingsViewRoute> {
                    io.github.zyrouge.symphony.ui.view.settings.DuplicateSongsSettingsView(context)
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.settings.BackupSettingsViewRoute> {
                    io.github.zyrouge.symphony.ui.view.settings.BackupSettingsView(context)
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.DiscoverChatRoute> { backStackEntry ->
                    io.github.zyrouge.symphony.ui.view.DiscoverChatView(context, backStackEntry.toRoute())
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.settings.RecommendationSettingsRoute> {
                    io.github.zyrouge.symphony.ui.view.settings.RecommendationSettings(context)
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.settings.LibraryStatsRoute> {
                    io.github.zyrouge.symphony.ui.view.settings.LibraryStatsView(context)
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.settings.LlmSettingsRoute> {
                    io.github.zyrouge.symphony.ui.view.settings.LlmSettingsView(context)
                }
                baseComposable<OnlineAlbumViewRoute> {
                    OnlineAlbumView(context, it.toRoute())
                }
                baseComposable<OnlineArtistViewRoute> {
                    OnlineArtistView(context, it.toRoute())
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.mood.MoodLibraryRoute> {
                    io.github.zyrouge.symphony.ui.view.mood.MoodLibraryView(context)
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.mood.MoodHistoryRoute> {
                    io.github.zyrouge.symphony.ui.view.mood.MoodHistoryView(context)
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.mood.MoodSeedPickerRoute> {
                    io.github.zyrouge.symphony.ui.view.mood.MoodSeedPicker(context)
                }
                baseComposable<io.github.zyrouge.symphony.ui.view.spotizer.SpotizerListImportRoute> {
                    io.github.zyrouge.symphony.ui.view.spotizer.SpotizerListImportView(context)
                }
                baseComposable<SpotizerDownloadsViewRoute> {
                    DownloadQueueView(context)
                }
                baseComposable<SpotizerSettingsViewRoute> {
                    SpotizerSettingsView(context)
                }
            }
        }
    }
}

private inline fun <reified T : Any> NavGraphBuilder.baseComposable(
    noinline content: @Composable (AnimatedContentScope.(NavBackStackEntry) -> Unit),
) {
    composable<T>(
        popEnterTransition = {
            when {
                isInitialRoute<SearchViewRoute>() -> ScaleTransition.scaleUp.enterTransition()
                isInitialRoute<NowPlayingViewRoute>() -> ScaleTransition.scaleUp.enterTransition()
                isInitialRoute<QueueViewRoute>() -> ScaleTransition.scaleUp.enterTransition()
                isInitialRoute<LyricsViewRoute>() -> ScaleTransition.scaleUp.enterTransition()
                else -> SlideTransition.slideRight.enterTransition()
            }
        },
        popExitTransition = {
            when {
                isInitialRoute<SearchViewRoute>() -> SlideTransition.slideUp.exitTransition()
                isInitialRoute<NowPlayingViewRoute>() -> SlideTransition.slideDown.exitTransition()
                isInitialRoute<QueueViewRoute>() -> SlideTransition.slideDown.exitTransition()
                isInitialRoute<LyricsViewRoute>() -> SlideTransition.slideDown.exitTransition()
                else -> SlideTransition.slideRight.exitTransition()
            }
        },
        enterTransition = {
            when {
                isTargetRoute<SearchViewRoute>() -> SlideTransition.slideDown.enterTransition()
                isTargetRoute<NowPlayingViewRoute>() -> SlideTransition.slideUp.enterTransition()
                isTargetRoute<QueueViewRoute>() -> SlideTransition.slideUp.enterTransition()
                isTargetRoute<LyricsViewRoute>() -> SlideTransition.slideUp.enterTransition()
                else -> SlideTransition.slideLeft.enterTransition()
            }
        },
        exitTransition = {
            when {
                isTargetRoute<SearchViewRoute>() -> ScaleTransition.scaleDown.exitTransition()
                isTargetRoute<NowPlayingViewRoute>() -> ScaleTransition.scaleDown.exitTransition()
                isTargetRoute<QueueViewRoute>() -> ScaleTransition.scaleDown.exitTransition()
                isTargetRoute<LyricsViewRoute>() -> ScaleTransition.scaleDown.exitTransition()
                else -> SlideTransition.slideLeft.exitTransition()
            }
        },
    ) {
        content(it)
    }
}

@OptIn(ExperimentalSerializationApi::class)
private inline fun <reified T> NavDestination.isRoute() =
    route?.contains(serializer<T>().descriptor.serialName) == true

@OptIn(ExperimentalSerializationApi::class)
private inline fun <reified T> AnimatedContentTransitionScope<NavBackStackEntry>.isInitialRoute() =
    initialState.destination.isRoute<T>()

@OptIn(ExperimentalSerializationApi::class)
private inline fun <reified T> AnimatedContentTransitionScope<NavBackStackEntry>.isTargetRoute() =
    targetState.destination.isRoute<T>()
