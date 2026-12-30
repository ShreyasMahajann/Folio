package com.shreyas.pdfreader.navigation

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.shreyas.pdfreader.AppContainer
import com.shreyas.pdfreader.ui.cover.CoverScreen
import com.shreyas.pdfreader.ui.cover.CoverViewModel
import com.shreyas.pdfreader.ui.library.LibraryScreen
import com.shreyas.pdfreader.ui.library.importErrorMessage
import com.shreyas.pdfreader.ui.pages.PagesScreen
import com.shreyas.pdfreader.ui.pages.PagesViewModel
import com.shreyas.pdfreader.ui.player.MiniPlayer
import com.shreyas.pdfreader.ui.player.PlayerSheet
import com.shreyas.pdfreader.ui.reader.ReaderScreen
import com.shreyas.pdfreader.ui.reader.ReaderViewModel
import com.shreyas.pdfreader.ui.search.SearchScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.receiveAsFlow

private const val LIBRARY = "library"
private const val READER = "reader"
private const val SEARCH = "search"
private const val COVER = "cover"
private const val PAGES = "pages"

@Composable
fun AppNav(container: AppContainer) {
    val navController = rememberNavController()
    val context = LocalContext.current

    // PDFs from "Open with" and the Share Sheet go into the library and open at once.
    LaunchedEffect(container, navController) {
        container.incomingDocuments.receiveAsFlow().collect { uri ->
            try {
                navController.openReader(container.repository.import(uri))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, importErrorMessage(e), Toast.LENGTH_LONG).show()
            }
        }
    }

    val voice by container.listening.state.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle(null)
    var playerOpen by rememberSaveable { mutableStateOf(false) }
    val route = navController.currentBackStackEntryAsState().value?.destination?.route
    // The reader shows the small player with its other controls, so a page stays a page.
    val mini = voice.takeIf { route != null && !route.startsWith(READER) }

    Column(Modifier.fillMaxSize()) {
        // The small player is above the navigation bar, so the screen has nothing to keep free there.
        val screen = if (mini != null) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier
        Box(screen.weight(1f)) { Screens(navController, onOpenPlayer = { playerOpen = true }) }
        mini?.let {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                MiniPlayer(it, container.listening, onOpen = { playerOpen = true }, modifier = Modifier.navigationBarsPadding())
            }
        }
    }
    val playing = voice
    val loaded = settings
    if (playerOpen && playing != null && loaded != null) {
        PlayerSheet(playing, loaded, container.listening, onDismiss = { playerOpen = false })
    }
}

@Composable
private fun Screens(navController: NavHostController, onOpenPlayer: () -> Unit) {
    NavHost(navController, startDestination = LIBRARY) {
        composable(LIBRARY) {
            LibraryScreen(
                onOpen = { navController.openReader(it) },
                onSearch = { navController.navigate(SEARCH) { launchSingleTop = true } },
                onChangeCover = { navController.navigate("$COVER/$it") { launchSingleTop = true } },
            )
        }
        composable(SEARCH) {
            val backToLibrary = { navController.popBackStack(LIBRARY, inclusive = false) }
            SearchScreen(onBack = { backToLibrary() }, onAdded = { backToLibrary() })
        }
        composable(
            route = "$READER/{${ReaderViewModel.DOCUMENT_ID_ARG}}",
            arguments = listOf(navArgument(ReaderViewModel.DOCUMENT_ID_ARG) { type = NavType.LongType }),
        ) { entry ->
            ReaderScreen(
                onBack = { navController.popBackStack(LIBRARY, inclusive = false) },
                onManagePages = {
                    val documentId = entry.arguments?.getLong(ReaderViewModel.DOCUMENT_ID_ARG)
                    navController.navigate("$PAGES/$documentId") { launchSingleTop = true }
                },
                onOpenPlayer = onOpenPlayer,
            )
        }
        composable(
            route = "$COVER/{${CoverViewModel.DOCUMENT_ID_ARG}}",
            arguments = listOf(navArgument(CoverViewModel.DOCUMENT_ID_ARG) { type = NavType.LongType }),
        ) {
            CoverScreen(onDone = { navController.popBackStack() })
        }
        composable(
            route = "$PAGES/{${PagesViewModel.DOCUMENT_ID_ARG}}",
            arguments = listOf(navArgument(PagesViewModel.DOCUMENT_ID_ARG) { type = NavType.LongType }),
        ) {
            PagesScreen(onBack = { navController.popBackStack() })
        }
    }
}

private fun NavHostController.openReader(documentId: Long) {
    // Only one reader on the back stack. Back always returns to the library.
    popBackStack(LIBRARY, inclusive = false)
    navigate("$READER/$documentId")
}
