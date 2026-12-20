package com.omnifiles.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.omnifiles.feature.browser.BrowserScreen
import com.omnifiles.feature.browser.BrowserViewModel
import com.omnifiles.feature.cleaner.CleanerScreen
import com.omnifiles.feature.home.AboutScreen
import com.omnifiles.feature.home.HomeScreen
import com.omnifiles.feature.home.HomeTool
import com.omnifiles.feature.security.SecurityScreen
import com.omnifiles.feature.tools.AnalyzerScreen
import com.omnifiles.feature.tools.TrashScreen
import com.omnifiles.feature.vault.VaultScreen
import com.omnifiles.feature.viewer.ViewerScreen
import kotlinx.serialization.Serializable

@Serializable data object HomeKey : NavKey
@Serializable data object BrowserKey : NavKey
@Serializable data class ViewerKey(val fileId: String) : NavKey
@Serializable data object AnalyzerKey : NavKey
@Serializable data object TrashKey : NavKey
@Serializable data object CleanerKey : NavKey
@Serializable data object SecurityKey : NavKey
@Serializable data object VaultKey : NavKey
@Serializable data object AboutKey : NavKey

/**
 * Home -> Browser -> Viewer, plus the tools. Navigation 3 with the Material 3 adaptive list-detail strategy:
 * the Browser and Viewer sit side by side on wide windows and stack on phones.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class, ExperimentalMaterial3Api::class)
@Composable
fun AppNav() {
    val backStack = rememberNavBackStack(HomeKey)
    val browser: BrowserViewModel = hiltViewModel()
    val listDetail = rememberListDetailSceneStrategy<NavKey>()

    fun openLocation(id: String) {
        browser.openById(id)
        if (backStack.lastOrNull() !is BrowserKey) backStack.add(BrowserKey)
    }
    fun back() { backStack.removeLastOrNull() }

    NavDisplay(
        backStack = backStack,
        onBack = ::back,
        sceneStrategies = listOf(listDetail),
        entryProvider = entryProvider {
            entry<HomeKey> {
                HomeScreen(
                    onOpenRoot = ::openLocation,
                    onOpenAbout = { backStack.add(AboutKey) },
                    onOpenTool = { tool ->
                        backStack.add(
                            when (tool) {
                                HomeTool.ANALYZER -> AnalyzerKey
                                HomeTool.TRASH -> TrashKey
                                HomeTool.CLEANER -> CleanerKey
                                HomeTool.SECURITY -> SecurityKey
                                HomeTool.VAULT -> VaultKey
                            }
                        )
                    },
                )
            }
            entry<BrowserKey>(
                metadata = ListDetailSceneStrategy.listPane(
                    detailPlaceholder = {
                        Box(Modifier.fillMaxSize(), Alignment.Center) { Text("Select a file to preview it here") }
                    },
                ),
            ) {
                BrowserScreen(onOpenFile = { file ->
                    // In two-pane mode a new selection replaces the current preview instead of stacking up.
                    if (backStack.lastOrNull() is ViewerKey) back()
                    backStack.add(ViewerKey(file.id))
                })
            }
            entry<ViewerKey>(metadata = ListDetailSceneStrategy.detailPane()) { key ->
                ViewerScreen(fileId = key.fileId, onBack = ::back)
            }
            entry<AnalyzerKey> { AnalyzerScreen(onBack = ::back, onOpenFolder = ::openLocation) }
            entry<TrashKey> { TrashScreen(onBack = ::back) }
            entry<CleanerKey> { CleanerScreen(onBack = ::back) }
            entry<SecurityKey> { SecurityScreen(onBack = ::back) }
            entry<AboutKey> { AboutScreen(onBack = ::back) }
            entry<VaultKey> { VaultScreen(onBack = ::back, onPreview = { id -> backStack.add(ViewerKey(id)) }) }
        },
    )
}
