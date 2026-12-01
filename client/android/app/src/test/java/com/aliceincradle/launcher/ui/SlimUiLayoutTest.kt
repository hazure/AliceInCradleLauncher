package com.aliceincradle.launcher.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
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
    fun mainScreenHasThreeTabsMoreLayoutAndSubpageNavigationWithoutFabs() {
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

            // Bottom bar tabs: HOME, DOWNLOAD, MORE only; FILES removed
            composeRule.onNodeWithText("主页").assertExists()
            composeRule.onNodeWithText("下载").assertExists()
            composeRule.onNodeWithText("更多").assertExists()
            composeRule.onNodeWithText("文件夹").assertDoesNotExist()
            composeRule.onNodeWithText("设置").assertDoesNotExist()

            // Home is completely empty & no FAB / cards
            composeRule.onNodeWithTag("home_empty_container").assertExists()
            composeRule.onNodeWithTag("home_play_fab").assertDoesNotExist()
            composeRule.onNodeWithText("BepInEx 注入状态").assertDoesNotExist()
            composeRule.onNodeWithText("硬件与运行环境（动态探测）").assertDoesNotExist()

            // Switch to MORE -> displays centered Logo + minimal version + two extensible pill buttons
            composeRule.onNodeWithText("更多").performClick()
            composeRule.waitForIdle()
            assertEquals(MainTab.MORE, vm.uiState.value.selectedTab)
            assertEquals(MoreDestination.MENU, vm.uiState.value.moreDestination)
            composeRule.onNodeWithTag("more_menu_screen").assertExists()
            composeRule.onNodeWithTag("more_logo_showcase").assertExists()
            composeRule.onNodeWithTag("more_brand_banner").assertExists()
            composeRule.onNodeWithTag("more_minimal_version").assertExists()
            composeRule.onNodeWithTag("more_menu_settings").assertExists()
            composeRule.onNodeWithTag("more_menu_about").assertExists()
            composeRule.onNodeWithTag("home_play_fab").assertDoesNotExist()

            // Tap "设置" pill -> enters blank Settings subpage with back button, then returns
            composeRule.onNodeWithTag("more_menu_settings").performClick()
            composeRule.waitForIdle()
            assertEquals(MoreDestination.SETTINGS, vm.uiState.value.moreDestination)
            composeRule.onNodeWithTag("settings_empty_container").assertExists()
            composeRule.onNodeWithTag("more_subpage_back").assertExists().performClick()
            composeRule.waitForIdle()
            assertEquals(MoreDestination.MENU, vm.uiState.value.moreDestination)

            // Tap "关于" pill -> enters About subpage with updated card order & removed top logo card
            composeRule.onNodeWithTag("more_menu_about").performClick()
            composeRule.waitForIdle()
            assertEquals(MoreDestination.ABOUT, vm.uiState.value.moreDestination)
            composeRule.onNodeWithTag("about_version_card").assertDoesNotExist()
            composeRule.onNodeWithTag("about_update_card").assertExists()
            composeRule.onNodeWithTag("about_current_version_text").assertExists()
            composeRule.onNodeWithTag("about_edition_text").assertExists()
            composeRule.onNodeWithTag("update_channel_main").assertExists()
            composeRule.onNodeWithTag("update_channel_dev").assertExists()
            composeRule.onNodeWithTag("update_channel_nocheck_dev").assertExists()
            composeRule.onNodeWithTag("about_check_update_button").assertExists()
            composeRule.onNodeWithTag("about_repo_card").performScrollTo().assertExists()
            composeRule.onNodeWithTag("about_repo_mit_badge").assertExists()
            composeRule.onNodeWithTag("about_repo_open_button").assertExists()
            composeRule.onNodeWithTag("about_repo_copy_button").assertExists()
            composeRule.onNodeWithText("hazure/AICLauncher").assertExists()
            composeRule.onNodeWithTag("about_mit_card").performScrollTo().assertExists()
            composeRule.onNodeWithTag("about_disclaimer_card").assertExists()
            composeRule.onNodeWithTag("about_credits_card").performScrollTo().assertExists()

            // Verify vertical order: 检查更新 -> AICL 官方仓库 -> MIT/免责声明 -> 致谢清单
            val orderedCardTags = composeRule.onNodeWithTag("about_subpage_container")
                .fetchSemanticsNode()
                .children
                .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
            assertEquals(
                listOf("about_update_card", "about_repo_card", "about_mit_card", "about_credits_card"),
                orderedCardTags
            )
            val updateY = composeRule.onNodeWithTag("about_update_card").fetchSemanticsNode().positionInRoot.y
            val repoY = composeRule.onNodeWithTag("about_repo_card").fetchSemanticsNode().positionInRoot.y
            val mitY = composeRule.onNodeWithTag("about_mit_card").fetchSemanticsNode().positionInRoot.y
            val creditsY = composeRule.onNodeWithTag("about_credits_card").fetchSemanticsNode().positionInRoot.y
            assertTrue("Expected Update < Repo ($updateY < $repoY)", updateY < repoY)
            assertTrue("Expected Repo < MIT ($repoY < $mitY)", repoY < mitY)
            assertTrue("Expected MIT < Credits ($mitY < $creditsY)", mitY < creditsY)

            composeRule.onNodeWithTag("more_subpage_back").assertExists().performClick()
            composeRule.waitForIdle()
            assertEquals(MoreDestination.MENU, vm.uiState.value.moreDestination)

            // System back handler helper
            vm.openMoreDestination(MoreDestination.ABOUT)
            assertTrue(vm.navigateBackInMore())
            assertEquals(MoreDestination.MENU, vm.uiState.value.moreDestination)
            assertFalse(vm.navigateBackInMore())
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
