package com.aliceincradle.launcher.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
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
    fun mainScreenHasThreeTabsEmptyHomeAndSettingsAndZeroFabs() {
        assertEquals(listOf(MainTab.HOME, MainTab.DOWNLOAD, MainTab.SETTINGS), MainTab.entries)

        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            autoFetchCatalog = false
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        controller.get().setContent {
            MaterialTheme {
                MainScreen(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // Bottom bar tabs: HOME, DOWNLOAD, SETTINGS only; FILES removed
        composeRule.onNodeWithText("主页").assertExists()
        composeRule.onNodeWithText("下载").assertExists()
        composeRule.onNodeWithText("设置").assertExists()
        composeRule.onNodeWithText("文件夹").assertDoesNotExist()

        // Home is completely empty & no FAB / cards
        composeRule.onNodeWithTag("home_empty_container").assertExists()
        composeRule.onNodeWithTag("home_play_fab").assertDoesNotExist()
        composeRule.onNodeWithText("BepInEx 注入状态").assertDoesNotExist()
        composeRule.onNodeWithText("硬件与运行环境（动态探测）").assertDoesNotExist()

        // Switch to Settings -> completely empty & no FAB / diagnostic / container cards
        composeRule.onNodeWithText("设置").performClick()
        composeRule.waitForIdle()
        assertEquals(MainTab.SETTINGS, vm.uiState.value.selectedTab)
        composeRule.onNodeWithTag("settings_empty_container").assertExists()
        composeRule.onNodeWithTag("settings_card_diagnostics_logging").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_card_modules").assertDoesNotExist()
        composeRule.onNodeWithTag("home_play_fab").assertDoesNotExist()
    }

    @Test
    fun manualShortCodeDialogStateStaysOnDownloadWithoutSwitchingToSettings() {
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
