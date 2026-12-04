package com.aliceincradle.launcher.ui

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.runtime.GameInstallScanner
import com.aliceincradle.launcher.runtime.GameRuntimeBackend
import com.aliceincradle.launcher.runtime.GameRuntimeBackendRegistry
import com.aliceincradle.launcher.runtime.RuntimeLaunchRequest
import com.aliceincradle.launcher.runtime.RuntimeLaunchResult
import com.aliceincradle.launcher.runtime.StoragePathProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
class GameDiscoveryAndLaunchPickerTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val testBackendId = "test_game_discovery_backend"
    private val launchedRequests = mutableListOf<RuntimeLaunchRequest>()

    @Before
    fun setUp() {
        launchedRequests.clear()
        cleanGamesDirs(ApplicationProvider.getApplicationContext())
        GameRuntimeBackendRegistry.register(
            object : GameRuntimeBackend {
                override val backendId: String = testBackendId
                override val displayName: String = "Test Runtime"
                override val priority: Int = 999
                override fun isAvailable(): Boolean = true
                override suspend fun launch(request: RuntimeLaunchRequest): RuntimeLaunchResult {
                    launchedRequests.add(request)
                    return RuntimeLaunchResult(
                        success = true,
                        backendId = backendId,
                        message = "Launched ${request.executableFile.name}",
                        exitCode = 0
                    )
                }
            }
        )
    }

    @After
    fun tearDown() {
        GameRuntimeBackendRegistry.unregister(testBackendId)
        cleanGamesDirs(ApplicationProvider.getApplicationContext())
    }

    private fun cleanGamesDirs(ctx: Context) {
        GameInstallScanner.clearActiveInstance(ctx)
        StoragePathProvider.resolveGamesRoot(ctx).deleteRecursively()
        File(ctx.filesDir, "Games").deleteRecursively()
    }

    @Test
    fun singleMatchingAliceDirectoryLaunchesDirectlyWithoutChooser() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val gamesRoot = StoragePathProvider.resolveGamesRoot(ctx).apply { mkdirs() }

        // Unrelated directory should be ignored even when containing stub.exe
        val otherDir = File(gamesRoot, "OtherGame").apply { mkdirs() }
        File(otherDir, "stub.exe").writeText("ignore")

        // Single matching Alice keyword directory with nested AliceInCradle.exe (mixed case)
        val aliceDir = File(gamesRoot, "Alice_ver030i/nested").apply { mkdirs() }
        val exe = File(aliceDir, "aliceincradle.exe").apply { writeText("MZ") }

        val discovered = GameInstallScanner.discoverGameCandidates(ctx)
        assertEquals(1, discovered.size)
        assertEquals("Alice_ver030i", discovered.first().dirName)
        assertEquals(exe.canonicalPath, discovered.first().executableFile.canonicalPath)

        val vm = MainViewModel(ioDispatcher = Dispatchers.Unconfined, autoFetchCatalog = false)
        vm.attachContext(ctx)
        assertTrue(vm.uiState.value.homePage.hasPlayableGame)
        assertEquals("Alice_ver030i", vm.uiState.value.homePage.activeGameDirName)

        vm.launchGame()
        assertTrue(vm.uiState.value.pendingGameChoices.isEmpty())
        assertEquals(1, launchedRequests.size)
        assertEquals(exe.canonicalPath, launchedRequests.first().executableFile.canonicalPath)
    }

    @Test
    fun multipleMatchingDirectoriesOpenInAppChooserAndLaunchSelectedCandidate() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val gamesRoot = StoragePathProvider.resolveGamesRoot(ctx).apply { mkdirs() }

        val dirA = File(gamesRoot, "0.30i-AliceInCradle").apply { mkdirs() }
        val exeA = File(dirA, "AliceInCradle.exe").apply { writeText("MZ-A") }
        dirA.setLastModified(System.currentTimeMillis() - 10_000L)

        val dirB = File(gamesRoot, "Alice_ModBuild").apply { mkdirs() }
        val nestedB = File(dirB, "bin").apply { mkdirs() }
        val exeB = File(nestedB, "stub.exe").apply { writeText("MZ-B") }
        dirB.setLastModified(System.currentTimeMillis())

        val vm = MainViewModel(ioDispatcher = Dispatchers.Unconfined, autoFetchCatalog = false)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            vm.attachContext(ctx)
            assertEquals(2, vm.uiState.value.homePage.discoveredGameCount)
            assertTrue(vm.uiState.value.homePage.hasPlayableGame)

            vm.launchGame()

            // Must NOT launch yet; must populate pendingGameChoices with 2 options for the in-app picker dialog
            assertEquals(0, launchedRequests.size)
            assertEquals(2, vm.uiState.value.pendingGameChoices.size)

            controller.get().setContent {
                MaterialTheme {
                    GameLaunchChooserList(
                        candidates = vm.uiState.value.pendingGameChoices,
                        onSelect = { candidate -> vm.selectGameCandidateToLaunch(candidate) }
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("game_launch_picker_list").assertExists()
            composeRule.onNodeWithTag("game_launch_choice_0").assertExists()
            composeRule.onNodeWithTag("game_launch_choice_1").assertExists()

            val expectedSecondChoice = vm.uiState.value.pendingGameChoices[1]
            composeRule.onNodeWithTag("game_launch_choice_1").performClick()
            composeRule.waitForIdle()

            assertTrue(vm.uiState.value.pendingGameChoices.isEmpty())
            assertEquals(1, launchedRequests.size)
            assertEquals(
                expectedSecondChoice.executableFile.canonicalPath,
                launchedRequests.first().executableFile.canonicalPath
            )
            assertTrue(
                launchedRequests.first().executableFile.canonicalPath == exeA.canonicalPath ||
                    launchedRequests.first().executableFile.canonicalPath == exeB.canonicalPath
            )
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun emptyGamesDirShowsMissingGamePopupDialog() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        StoragePathProvider.resolveGamesRoot(ctx).mkdirs()

        val vm = MainViewModel(ioDispatcher = Dispatchers.Unconfined, autoFetchCatalog = false)
        vm.attachContext(ctx)
        vm.launchGame()

        assertEquals(0, launchedRequests.size)
        assertTrue(vm.uiState.value.pendingGameChoices.isEmpty())
        assertNotNull(vm.uiState.value.popupDialog)
        assertEquals("缺少游戏本体", vm.uiState.value.popupDialog?.title)
    }

    @Test
    fun missingBox64WineRuntimeShowsActionablePopupWithoutPlaceholderInterception() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        GameRuntimeBackendRegistry.unregister(testBackendId)
        val gamesRoot = StoragePathProvider.resolveGamesRoot(ctx).apply { mkdirs() }
        val aliceDir = File(gamesRoot, "0.30i-AliceInCradle").apply { mkdirs() }
        File(aliceDir, "AliceInCradle.exe").writeText("MZ")

        val vm = MainViewModel(ioDispatcher = Dispatchers.Unconfined, autoFetchCatalog = false)
        vm.attachContext(ctx)
        // Without Wine binaries on disk, Box64WineRuntimeBackend.isAvailable() is false and NO placeholder intercepts launch
        vm.launchGame()

        assertEquals(0, launchedRequests.size)
        assertEquals(GameLaunchPhase.FAILED, vm.uiState.value.gameRuntime.phase)
        assertNotNull(vm.uiState.value.popupDialog)
        assertEquals("运行组件未就绪", vm.uiState.value.popupDialog?.title)
        assertEquals("navigate_download", vm.uiState.value.popupDialog?.confirmActionId)
    }
}
