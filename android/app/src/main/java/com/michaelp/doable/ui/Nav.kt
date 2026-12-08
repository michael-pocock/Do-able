package com.michaelp.doable.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
    NavHost(nav, startDestination = "home") {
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
