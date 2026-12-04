package com.aliceincradle.launcher.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.ComponentLayoutParser
import com.aliceincradle.launcher.capability.ComponentRoom
import com.aliceincradle.launcher.capability.RoomScanSummary
import com.aliceincradle.launcher.capability.UiTextSanitizer
import java.io.File
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun iconOnlyNavigationHomeGuidanceDynamicSettingsAndZeroEmoji() {
        assertEquals(listOf(MainTab.HOME, MainTab.DOWNLOAD, MainTab.MORE), MainTab.entries)

        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            autoFetchCatalog = false
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            controller.get().setContent {
                MaterialTheme {
                    MainScreen(viewModel = vm)
                }
            }
            composeRule.waitForIdle()

            // Bottom bar uses native icons only (no squeezed text labels under nav tabs)
            composeRule.onNodeWithTag("nav_tab_home").assertExists()
            composeRule.onNodeWithTag("nav_tab_download").assertExists()
            composeRule.onNodeWithTag("nav_tab_more").assertExists()
            assertEquals(0, composeRule.onAllNodesWithText("主页").fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithText("下载").fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithText("更多").fetchSemanticsNodes().size)
            assertTrue(composeRule.onAllNodesWithContentDescription("主页").fetchSemanticsNodes().isNotEmpty())
            assertTrue(composeRule.onAllNodesWithContentDescription("下载").fetchSemanticsNodes().isNotEmpty())
            assertTrue(composeRule.onAllNodesWithContentDescription("更多").fetchSemanticsNodes().isNotEmpty())

            // Unmounted component state: Home renders ONLY AICL basic info/config card + guidance (NO telemetry card, NO version/about strip, NO embedded downloader / log page)
            composeRule.onNodeWithTag("home_screen_container").assertExists()
            composeRule.onNodeWithTag("home_telemetry_card").assertDoesNotExist()
            composeRule.onNodeWithTag("home_aicl_self_card").assertExists()
            composeRule.onNodeWithTag("home_aicp_install_guidance").assertExists()
            composeRule.onNodeWithTag("home_action_rail").assertExists()
            assertEquals(0, composeRule.onAllNodesWithText("启动器版本").fetchSemanticsNodes().size)
            composeRule.onNodeWithTag("runtime_log_console").assertDoesNotExist()
            composeRule.onNodeWithTag("download_search_field").assertDoesNotExist()

            val selfBounds = composeRule.onNodeWithTag("home_aicl_self_card").getUnclippedBoundsInRoot()
            val unmountedRailBounds = composeRule.onNodeWithTag("home_action_rail").getUnclippedBoundsInRoot()
            assertTrue(
                "AICL basic card must not overlap right action rail (${selfBounds.right} <= ${unmountedRailBounds.left})",
                selfBounds.right <= unmountedRailBounds.left
            )

            // Navigate via More icon -> Menu -> Settings (AICL switches + no hardcoded component toggles)
            composeRule.onNodeWithTag("nav_tab_more").performClick()
            composeRule.waitForIdle()
            assertEquals(MainTab.MORE, vm.uiState.value.selectedTab)
            composeRule.onNodeWithTag("more_menu_screen").assertExists()
            composeRule.onNodeWithTag("more_menu_settings").performClick()
            composeRule.waitForIdle()
            assertEquals(MoreDestination.SETTINGS, vm.uiState.value.moreDestination)
            composeRule.onNodeWithTag("settings_subpage_container").assertExists()
            composeRule.onNodeWithTag("settings_aicl_card").assertExists()
            composeRule.onNodeWithTag("settings_no_component_layout_card").assertExists()

            // Toggle Smooth Animations & Predictive Back in More -> Settings
            assertTrue(vm.uiState.value.settings.smoothAnimationsEnabled)
            composeRule.onNodeWithTag("settings_switch_smooth_animations").performClick()
            composeRule.waitForIdle()
            assertFalse(vm.uiState.value.settings.smoothAnimationsEnabled)

            composeRule.onNodeWithTag("settings_switch_predictive_back").performClick()
            composeRule.waitForIdle()
            assertFalse(vm.uiState.value.settings.predictiveBackEnabled)

            // Inject a declared AICP room layout and verify Settings dynamically renders component group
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
            vm.applyRoomScanSummaryForTest(
                RoomScanSummary(
                    allocatedRooms = listOf(
                        ComponentRoom("aicp", fakeDir, File(fakeDir, "layout.json"), File(fakeDir, "h.json"), fakeDir, fakeDir)
                    ),
                    loadedLayouts = listOf(sampleLayout)
                )
            )
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("settings_declared_layout_aicp").performScrollTo().assertExists()
            composeRule.onNodeWithTag("settings_declared_toggle_box64_dynarec").assertExists()

            // Return to Menu -> About card order
            composeRule.onNodeWithTag("more_subpage_back").assertExists().performClick()
            composeRule.waitForIdle()
            assertEquals(MoreDestination.MENU, vm.uiState.value.moreDestination)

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

            // Switch back to Home and verify dynamically declared component card renders cleanly without telemetry card
            composeRule.onNodeWithTag("nav_tab_home").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("home_telemetry_card").assertDoesNotExist()
            composeRule.onNodeWithTag("home_aicp_declared_card").assertExists()
            composeRule.onNodeWithTag("home_action_launch_game").assertExists()

            val declaredBounds = composeRule.onNodeWithTag("home_aicp_declared_card").getUnclippedBoundsInRoot()
            val railBounds = composeRule.onNodeWithTag("home_action_rail").getUnclippedBoundsInRoot()
            val navBounds = composeRule.onNodeWithTag("main_bottom_navigation").getUnclippedBoundsInRoot()
            assertTrue(
                "Declared component card must remain comfortably wide (${declaredBounds.right - declaredBounds.left})",
                (declaredBounds.right - declaredBounds.left) >= 240.dp
            )
            assertTrue(
                "Lower status card must not overlap right action rail (${declaredBounds.right} <= ${railBounds.left})",
                declaredBounds.right <= railBounds.left
            )
            assertTrue(
                "Icon-only NavigationBar should stay compact (${navBounds.bottom - navBounds.top})",
                (navBounds.bottom - navBounds.top) <= 64.dp
            )
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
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
