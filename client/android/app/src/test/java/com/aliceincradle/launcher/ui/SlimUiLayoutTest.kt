package com.aliceincradle.launcher.ui

import android.os.Looper
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.ComponentLayoutParser
import com.aliceincradle.launcher.capability.ComponentRoom
import com.aliceincradle.launcher.capability.RoomScanSummary
import com.aliceincradle.launcher.capability.UiTextSanitizer
import com.aliceincradle.launcher.runtime.GameRuntimeBackend
import com.aliceincradle.launcher.runtime.GameRuntimeBackendRegistry
import com.aliceincradle.launcher.runtime.RuntimeLaunchRequest
import com.aliceincradle.launcher.runtime.RuntimeLaunchResult
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
class SlimUiLayoutTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun navigationBarHomeCtaMoreLogoPlacementLayeredBackStackAndSettingsBoundaries() {
        assertEquals(listOf(MainTab.HOME, MainTab.DOWNLOAD, MainTab.MORE), MainTab.entries)
        // Verify 4-tier typography scale
        assertEquals(22.sp, AiclTypography.headlineSmall.fontSize)
        assertEquals(16.sp, AiclTypography.titleMedium.fontSize)
        assertEquals(14.sp, AiclTypography.bodyMedium.fontSize)
        assertEquals(12.sp, AiclTypography.bodySmall.fontSize)

        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            autoFetchCatalog = false
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            controller.get().setContent {
                MaterialTheme(
                    colorScheme = lightColorScheme(),
                    typography = AiclTypography
                ) {
                    MainScreen(viewModel = vm)
                }
            }
            composeRule.waitForIdle()

            // 1. Bottom bar keeps 3 tabs, fixed height across transitions, selected label shown
            composeRule.onNodeWithTag("nav_tab_home").assertExists()
            composeRule.onNodeWithTag("nav_tab_download").assertExists()
            composeRule.onNodeWithTag("nav_tab_more").assertExists()
            composeRule.onNodeWithTag("nav_tab_label_home").assertExists()
            composeRule.onNodeWithTag("nav_tab_label_download").assertDoesNotExist()
            composeRule.onNodeWithTag("nav_tab_label_more").assertDoesNotExist()
            val initialNavBounds = composeRule.onNodeWithTag("main_bottom_navigation").getUnclippedBoundsInRoot()
            val initialNavHeight = initialNavBounds.bottom - initialNavBounds.top

            // 2. Home screen boundary: no settings button, no standalone refresh button, primary CTA has icon+verb & 20-24dp breathing room
            composeRule.onNodeWithTag("home_screen_container").assertExists()
            composeRule.onNodeWithTag("home_status_card").assertExists()
            composeRule.onNodeWithTag("home_self_to_settings_icon").assertDoesNotExist()
            composeRule.onNodeWithTag("home_declared_to_settings_icon").assertDoesNotExist()
            composeRule.onNodeWithTag("home_action_rail").assertDoesNotExist()
            composeRule.onNodeWithTag("home_primary_action").assertExists().assertIsEnabled()
            composeRule.onNodeWithText("导入游戏").assertExists()

            val homeBounds = composeRule.onNodeWithTag("home_screen_container").getUnclippedBoundsInRoot()
            val ctaBounds = composeRule.onNodeWithTag("home_primary_action").getUnclippedBoundsInRoot()
            val bottomGap = initialNavBounds.top - ctaBounds.bottom
            val rightGap = homeBounds.right - ctaBounds.right
            assertTrue("Primary CTA must keep >=20dp gap above bottom nav (was $bottomGap)", bottomGap >= 20.dp)
            assertTrue("Primary CTA must keep >=20dp gap from right edge (was $rightGap)", rightGap >= 20.dp)

            // 3. Navigate to More -> verify fixed bottom nav height & Logo anchored near ~2/3 height
            composeRule.onNodeWithTag("nav_tab_more").performClick()
            composeRule.waitForIdle()
            assertEquals(MainTab.MORE, vm.uiState.value.selectedTab)
            val moreNavBounds = composeRule.onNodeWithTag("main_bottom_navigation").getUnclippedBoundsInRoot()
            assertEquals(initialNavHeight, moreNavBounds.bottom - moreNavBounds.top)
            composeRule.onNodeWithTag("nav_tab_label_more").assertExists()
            composeRule.onNodeWithTag("nav_tab_label_home").assertDoesNotExist()

            composeRule.onNodeWithTag("more_menu_screen").assertExists()
            val moreBounds = composeRule.onNodeWithTag("more_menu_screen").getUnclippedBoundsInRoot()
            val bannerBounds = composeRule.onNodeWithTag("more_brand_banner").getUnclippedBoundsInRoot()
            val versionBounds = composeRule.onNodeWithTag("more_minimal_version").getUnclippedBoundsInRoot()
            val moreHeight = (moreBounds.bottom - moreBounds.top).value
            val twoThirdsLineY = moreBounds.top.value + moreHeight * (2f / 3f)
            val bannerBottomRatio = (bannerBounds.bottom.value - moreBounds.top.value) / moreHeight
            assertTrue(
                "More Logo bottom should anchor right at ~2/3 height line (ratio=$bannerBottomRatio)",
                bannerBottomRatio in 0.62f..0.70f
            )
            assertTrue(
                "Version label should sit immediately below the 2/3 height line (${versionBounds.top.value} >= $twoThirdsLineY)",
                versionBounds.top.value >= twoThirdsLineY - 2f
            )

            // 4. Open Settings from More -> verify no redundant download jump button
            composeRule.onNodeWithTag("more_menu_settings").performClick()
            composeRule.waitForIdle()
            assertEquals(MoreDestination.SETTINGS, vm.uiState.value.moreDestination)
            assertEquals(SecondaryDestination.SETTINGS, vm.uiState.value.activeSecondaryPage)
            composeRule.onNodeWithTag("settings_subpage_container").assertExists()
            composeRule.onNodeWithTag("settings_aicl_card").assertExists()
            composeRule.onNodeWithTag("settings_no_component_layout_card").assertExists()
            composeRule.onNodeWithTag("settings_go_download_icon").assertDoesNotExist()

            // Toggle Smooth Animations & Predictive Back
            assertTrue(vm.uiState.value.settings.smoothAnimationsEnabled)
            composeRule.onNodeWithTag("settings_switch_smooth_animations").performClick()
            composeRule.waitForIdle()
            assertFalse(vm.uiState.value.settings.smoothAnimationsEnabled)

            composeRule.onNodeWithTag("settings_switch_predictive_back").performClick()
            composeRule.waitForIdle()
            assertFalse(vm.uiState.value.settings.predictiveBackEnabled)

            // Inject a declared AICP room layout and verify Settings renders declared toggle cleanly
            val sampleLayout = ComponentLayoutParser.parse(
                """
                {
                  "schemaVersion": 1,
                  "componentId": "aicp",
                  "displayName": "AICP Box64 + Wine",
                  "version": "v0.1.0g",
                  "buildNumber": "16",
                  "translator": "box64",
                  "components": [{"id": "box64", "displayName": "Box64", "version": "hangover-11.16"}],
                  "home": {
                    "title": "Box64 + Wine 环境",
                    "subtitle": "房间沙盒",
                    "statusFields": [{"key": "box64", "label": "Box64", "value": "hangover-11.16", "icon": "memory"}],
                    "guidance": {"incompleteTitle": "未就绪", "incompleteMessage": "去下载", "actionId": "navigate_download", "icon": "download"},
                    "actions": [{"id": "launch_game", "icon": "play_arrow", "contentDescription": "启动游戏", "visibleWhen": "idle", "primary": true}]
                  },
                  "settings": {
                    "groups": [{
                      "id": "box64_runtime",
                      "title": "Box64 转译",
                      "icon": "memory",
                      "items": [
                        {"key": "box64_dynarec", "type": "toggle", "title": "Box64 Dynarec", "description": "加速", "icon": "speed", "envKey": "BOX64_DYNAREC", "defaultValue": "1"}
                      ]
                    }]
                  }
                }
                """.trimIndent()
            ).getOrThrow()
            assertFalse(UiTextSanitizer.containsEmoji(sampleLayout.home.title))

            val fakeDir = File(controller.get().cacheDir, "fake_room_test")
            vm.applyHomeStateForTest {
                it.copy(
                    roomScan = RoomScanSummary(
                        allocatedRooms = listOf(
                            ComponentRoom("aicp", fakeDir, File(fakeDir, "layout.json"), File(fakeDir, "h.json"), fakeDir, fakeDir)
                        ),
                        loadedLayouts = listOf(sampleLayout)
                    ),
                    hasPlayableGame = true,
                    activeGameTitle = "AliceInCradle",
                    activeGameDirName = "0.30i-AliceInCradle"
                )
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("settings_declared_layout_aicp").performScrollTo().assertExists()
            composeRule.onNodeWithTag("settings_declared_toggle_box64_dynarec").assertExists()

            // Return to Menu -> About card order
            composeRule.onNodeWithTag("more_subpage_back").assertExists().performClick()
            composeRule.waitForIdle()
            assertEquals(MoreDestination.MENU, vm.uiState.value.moreDestination)
            assertEquals(MainTab.MORE, vm.uiState.value.selectedTab)

            composeRule.onNodeWithTag("more_menu_about").performClick()
            composeRule.waitForIdle()
            val orderedCardTags = composeRule.onNodeWithTag("about_subpage_container")
                .fetchSemanticsNode()
                .children
                .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
            assertEquals(
                listOf("about_update_card", "about_repo_card", "about_mit_card", "about_credits_card"),
                orderedCardTags
            )

            // 5. Switch to Home -> verify dynamic primary CTA transitions (启动游戏 / 正在启动… / 重新启动 + failure card)
            composeRule.onNodeWithTag("nav_tab_home").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("启动游戏").assertExists()

            vm.applyGameRuntimeForTest(GameRuntimeUiState(phase = GameLaunchPhase.LAUNCHING))
            composeRule.waitForIdle()
            composeRule.onNodeWithText("正在启动…").assertExists()
            composeRule.onNodeWithTag("home_primary_action").assertIsNotEnabled()

            vm.applyGameRuntimeForTest(
                GameRuntimeUiState(
                    phase = GameLaunchPhase.FAILED,
                    errorMessage = "启动超时，请重试或导出日志排查"
                )
            )
            composeRule.waitForIdle()
            composeRule.onNodeWithText("重新启动").assertExists()
            composeRule.onNodeWithTag("home_primary_action").assertIsEnabled()
            composeRule.onNodeWithTag("home_failure_card").assertExists()
            composeRule.onNodeWithTag("home_failure_retry_button").assertExists()
            composeRule.onNodeWithTag("home_failure_export_log_button").assertExists()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun layeredBackStackReturnsToOriginatingTabInsteadOfHardcodingMore() {
        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            autoFetchCatalog = false
        )
        // Enter Settings from HOME -> back returns to HOME
        vm.selectTab(MainTab.HOME)
        vm.openSecondaryPage(SecondaryDestination.SETTINGS)
        assertEquals(MainTab.HOME, vm.uiState.value.selectedTab)
        assertEquals(SecondaryDestination.SETTINGS, vm.uiState.value.activeSecondaryPage)
        assertTrue(vm.popSecondaryPage())
        assertEquals(MainTab.HOME, vm.uiState.value.selectedTab)
        assertNull(vm.uiState.value.activeSecondaryPage)

        // Enter Settings from DOWNLOAD -> back returns to DOWNLOAD
        vm.selectTab(MainTab.DOWNLOAD)
        vm.openSecondaryPage(SecondaryDestination.SETTINGS)
        assertEquals(MainTab.DOWNLOAD, vm.uiState.value.selectedTab)
        assertEquals(SecondaryDestination.SETTINGS, vm.uiState.value.activeSecondaryPage)
        assertTrue(vm.popSecondaryPage())
        assertEquals(MainTab.DOWNLOAD, vm.uiState.value.selectedTab)
        assertNull(vm.uiState.value.activeSecondaryPage)
    }

    @Test
    fun smallWindowModeKeepsHomePrimaryCtaVisibleAndUnclipped() {
        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            autoFetchCatalog = false
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            controller.get().setContent {
                MaterialTheme(
                    colorScheme = lightColorScheme(),
                    typography = AiclTypography
                ) {
                    Box(modifier = Modifier.size(width = 320.dp, height = 300.dp)) {
                        MainScreen(viewModel = vm)
                    }
                }
            }
            composeRule.waitForIdle()
            val containerBounds = composeRule.onNodeWithTag("home_screen_container").getUnclippedBoundsInRoot()
            val ctaBounds = composeRule.onNodeWithTag("home_primary_action").getUnclippedBoundsInRoot()
            assertTrue("CTA top must remain inside viewport", ctaBounds.top >= containerBounds.top)
            assertTrue("CTA bottom must remain inside viewport", ctaBounds.bottom <= containerBounds.bottom)
            assertTrue("CTA right must keep breathing margin", (containerBounds.right - ctaBounds.right) >= 20.dp)
            assertTrue("CTA bottom must keep breathing margin", (containerBounds.bottom - ctaBounds.bottom) >= 20.dp)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun stalledLaunchTimesOutAndResetsButtonStateWithoutLocking() {
        val backendId = "test_stalled_launch_backend"
        GameRuntimeBackendRegistry.register(
            object : GameRuntimeBackend {
                override val backendId: String = backendId
                override val displayName: String = "Stalled Backend"
                override val priority: Int = 1000
                override fun isAvailable(): Boolean = true
                override suspend fun launch(request: RuntimeLaunchRequest): RuntimeLaunchResult {
                    delay(10_000L)
                    return RuntimeLaunchResult(true, backendId, "late", 0)
                }
            }
        )
        val tmpDir = kotlin.io.path.createTempDirectory("aicl_timeout_test").toFile()
        val exe = File(tmpDir, "AliceInCradle.exe").apply { writeText("MZ") }
        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Default,
            autoFetchCatalog = false,
            launchStartupTimeoutMs = 150L,
            stopTimeoutMs = 150L
        )
        try {
            vm.launchGame(gameDir = tmpDir, executableFile = exe)
            val deadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < deadline && vm.uiState.value.gameRuntime.phase == GameLaunchPhase.LAUNCHING) {
                Thread.sleep(25L)
            }
            assertEquals(GameLaunchPhase.FAILED, vm.uiState.value.gameRuntime.phase)
            val action = resolveHomePrimaryAction(
                vm.uiState.value.homePage.copy(
                    hasPlayableGame = true,
                    roomScan = RoomScanSummary(
                        loadedLayouts = listOf(
                            ComponentLayoutParser.parse(
                                """{"schemaVersion":1,"componentId":"aicp","displayName":"AICP","version":"1.0","home":{"title":"T"},"settings":{"groups":[]}}"""
                            ).getOrThrow()
                        )
                    )
                ),
                vm.uiState.value.gameRuntime
            )
            assertTrue("Primary CTA must recover to enabled state after timeout", action.enabled)
            assertEquals("重新启动", action.label)
        } finally {
            GameRuntimeBackendRegistry.unregister(backendId)
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun predictiveBackVisualStateProvidesStrongScaleDirectionShiftAndCorners() {
        val idle = computePredictiveBackVisualState(0f, BackEventCompat.EDGE_LEFT, 0f, 3f, isSecondaryPage = true)
        assertEquals(1f, idle.scale, 0.001f)
        assertEquals(0f, idle.cornerRadiusDp, 0.001f)

        val leftSwipe = computePredictiveBackVisualState(0.8f, BackEventCompat.EDGE_LEFT, 30f, 3f, isSecondaryPage = true)
        val rightSwipe = computePredictiveBackVisualState(0.8f, BackEventCompat.EDGE_RIGHT, -30f, 3f, isSecondaryPage = true)
        assertTrue("Secondary page scale must shrink noticeably (${leftSwipe.scale})", leftSwipe.scale <= 0.90f)
        assertTrue("Left-edge swipe translates right (${leftSwipe.translationX})", leftSwipe.translationX > 60f)
        assertTrue("Right-edge swipe translates left (${rightSwipe.translationX})", rightSwipe.translationX < -60f)
        assertTrue("Rounded corner transition must be clearly visible (${leftSwipe.cornerRadiusDp}dp)", leftSwipe.cornerRadiusDp >= 20f)
        assertTrue("Scrim backdrop activates during drag (${leftSwipe.scrimAlpha})", leftSwipe.scrimAlpha > 0f)
    }

    @Test
    fun coreRuntimeWithoutLayoutFileShowsConsistentReadyStateAndLaunchCta() {
        val noLayoutReadyState = HomeStatusUiState(
            roomScan = RoomScanSummary(coreRuntimeReady = true),
            hasPlayableGame = true,
            activeGameDirName = "0.30i-AliceInCradle"
        )
        assertTrue(noLayoutReadyState.isRuntimeReady)
        val action = resolveHomePrimaryAction(noLayoutReadyState, GameRuntimeUiState())
        assertEquals("启动游戏", action.label)
        assertEquals("launch_game", action.actionId)
        assertTrue(action.enabled)
    }

    @Test
    fun manualShortCodeDialogStateStaysOnDownloadWithoutLeavingTab() {
        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            autoFetchCatalog = false
        )
        vm.selectTab(MainTab.DOWNLOAD)
        vm.onShortCodeCaptureCancelled(openManualDialog = true)
        assertEquals(MainTab.DOWNLOAD, vm.uiState.value.selectedTab)
        assertTrue(vm.uiState.value.downloadPage.manualShortCode.isDialogOpen)

        vm.updateManualShortCodeDraft("AbC12")
        vm.confirmManualShortCode()
        assertFalse(vm.uiState.value.downloadPage.manualShortCode.isDialogOpen)
        assertTrue(vm.getDownloadCoordinator().loadCachedShortCode()?.shortCode == "AbC12")
    }
}
