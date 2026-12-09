package com.michaelp.doable.ui

import androidx.activity.BackEventCompat
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.michaelp.doable.DoableApp
import com.michaelp.doable.ui.detail.TaskDetailScreen
import com.michaelp.doable.ui.home.HomeScreen
import com.michaelp.doable.ui.ms.MicrosoftScreen
import com.michaelp.doable.ui.settings.SettingsScreen
import com.michaelp.doable.ui.share.ShareScreen
import com.michaelp.doable.ui.tasks.ListKind
import com.michaelp.doable.ui.tasks.RecycleBinScreen
import com.michaelp.doable.ui.tasks.TaskListScreen

// Screen transitions. Navigation Compose's defaults are a 700 ms cross-fade and, for a
// predictive back swipe, the "shrinking window" scale-out, which felt slow once a list had
// fully opened. Instead a screen slides in from the side and slides back out the same way,
// whether it is closed with the back arrow or with a swipe from the screen edge (where it
// follows the finger and finishes quickly on release).
private const val NAV_MS = 250
private fun <T> navSpec() = tween<T>(NAV_MS, easing = FastOutSlowInEasing)

private val navEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
    slideInHorizontally(navSpec()) { it } + fadeIn(navSpec())
}
private val navExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
    slideOutHorizontally(navSpec()) { -it / 4 } + fadeOut(navSpec(), targetAlpha = 0.6f)
}
private val navPopEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
    slideInHorizontally(navSpec()) { -it / 4 } + fadeIn(navSpec(), initialAlpha = 0.6f)
}
private val navPopExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
    slideOutHorizontally(navSpec()) { it }
}

// Swipe from the right edge slides the screen out to the left; from the left edge, to the right.
private val navPredictivePopEnter: AnimatedContentTransitionScope<NavBackStackEntry>.(Int) -> EnterTransition =
    { edge ->
        slideInHorizontally(navSpec()) { if (edge == BackEventCompat.EDGE_RIGHT) it / 4 else -it / 4 } +
            fadeIn(navSpec(), initialAlpha = 0.6f)
    }
private val navPredictivePopExit: AnimatedContentTransitionScope<NavBackStackEntry>.(Int) -> ExitTransition =
    { edge ->
        slideOutHorizontally(navSpec()) { if (edge == BackEventCompat.EDGE_RIGHT) -it else it }
    }

@Composable
fun DoableNav(app: DoableApp, openRoute: String? = null, onOpened: () -> Unit = {}) {
    val nav = rememberNavController()
    // Opened from a notification: show that task or list on top of Home.
    LaunchedEffect(openRoute) {
        val route = openRoute ?: return@LaunchedEffect
        val (kind, id) = route.split("/", limit = 2)
        if (kind == "task") nav.navigate("task/$id") else nav.navigate("list/${ListKind.LIST.name}/$id")
        onOpened()
    }
    NavHost(
        nav,
        startDestination = "home",
        enterTransition = navEnter,
        exitTransition = navExit,
        popEnterTransition = navPopEnter,
        popExitTransition = navPopExit,
        predictivePopEnterTransition = navPredictivePopEnter,
        predictivePopExitTransition = navPredictivePopExit,
    ) {
        composable("home") {
            HomeScreen(
                app = app,
                openList = { kind, id -> nav.navigate("list/${kind.name}/${id ?: "-"}") },
                openSettings = { nav.navigate("settings") },
            )
        }
        composable("settings") {
            SettingsScreen(app = app, back = { nav.popBackStack() }, openMicrosoft = { nav.navigate("microsoft") })
        }
        composable("microsoft") { MicrosoftScreen(app = app, back = { nav.popBackStack() }) }
        composable("list/{kind}/{id}") { entry ->
            val kind = ListKind.valueOf(entry.arguments?.getString("kind") ?: ListKind.LIST.name)
            val id = entry.arguments?.getString("id")?.takeUnless { it == "-" }
            TaskListScreen(
                app = app,
                kind = kind,
                listId = id,
                back = { nav.popBackStack() },
                openTask = { nav.navigate("task/$it") },
                openShare = { nav.navigate("share/$it") },
                openBin = { nav.navigate("bin/$it") },
                openList = { nav.navigate("list/${ListKind.LIST.name}/$it") { popUpTo("home") } },
            )
        }
        composable("share/{id}") { entry ->
            ShareScreen(app = app, listId = entry.arguments?.getString("id") ?: "", back = { nav.popBackStack() })
        }
        composable("bin/{id}") { entry ->
            RecycleBinScreen(app = app, listId = entry.arguments?.getString("id") ?: "", back = { nav.popBackStack() })
        }
        composable("task/{id}") { entry ->
            TaskDetailScreen(
                app = app,
                taskId = entry.arguments?.getString("id") ?: "",
                back = { nav.popBackStack() },
            )
        }
    }
}
