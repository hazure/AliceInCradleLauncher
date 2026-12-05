package com.aliceincradle.launcher.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.data.CatalogCategory
import com.aliceincradle.launcher.data.CatalogChannel
import com.aliceincradle.launcher.data.CatalogOriginType
import com.aliceincradle.launcher.data.CatalogSourceType
import com.aliceincradle.launcher.data.DownloadCatalogItem
import com.aliceincradle.launcher.data.DownloadContentStatus
import com.aliceincradle.launcher.data.UninstallDialogState
import org.junit.Assert.assertEquals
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
class T46ComposeCardTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun compactCardHidesPlaceholderLogoAndDetailDialogExposesMetadataAndActions() {
        val sampleItem = DownloadCatalogItem(
            id = "mod-no-icon",
            title = "无图标模组",
            tags = listOf("qol"),
            sizeLabel = "128 KB",
            status = DownloadContentStatus.AVAILABLE,
            logoText = "Logo",
            iconUrl = null,
            version = "1.0.0",
            categoryEnum = CatalogCategory.MOD,
            channelEnum = CatalogChannel.STABLE,
            sourceTypeEnum = CatalogSourceType.GITHUB,
            originTypeEnum = CatalogOriginType.ORIGINAL,
            downloadUrl = "https://github.com/example/no-icon-mod/releases/download/v1.0.0/mod.zip",
            sourceUrl = "https://github.com/example/no-icon-mod",
            author = "Tester",
            license = "MIT",
            releaseDate = "2026-05-01",
            sha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        )
        var downloadTriggeredId: String? = null
        var openedSourceUrl: String? = null
        val detailItemState = mutableStateOf<DownloadCatalogItem?>(null)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            controller.get().setContent {
                MaterialTheme {
                    DownloadCatalogRowCard(
                        item = sampleItem,
                        onDownloadClick = { downloadTriggeredId = it },
                        onCancelDownload = {},
                        onOpenDownloadedFile = {},
                        onDetailClick = { detailItemState.value = it }
                    )
                    detailItemState.value?.let { selected ->
                        DownloadCatalogDetailBody(
                            item = selected,
                            onOpenExternalUrl = { openedSourceUrl = it }
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("无图标模组").assertExists()
            composeRule.onNodeWithText("Logo").assertDoesNotExist()
            composeRule.onNodeWithText("Tester · 模组").assertExists()
            composeRule.onNodeWithText("未分类组件").assertDoesNotExist()
            composeRule.onNodeWithText("不可视化引擎").assertDoesNotExist()
            composeRule.onNodeWithText("可视化引擎").assertDoesNotExist()
            composeRule.onNodeWithTag("download_action_mod-no-icon").assertExists().performClick()
            assertEquals("mod-no-icon", downloadTriggeredId)

            composeRule.onNodeWithTag("download_detail_mod-no-icon").assertExists().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("软件版权：MIT").assertExists()
            composeRule.onNodeWithText("不可视化引擎").assertDoesNotExist()
            composeRule.onNodeWithTag("download_detail_copy_sha_button").assertExists()
            composeRule.onNodeWithTag("download_detail_open_source_button").assertExists().performClick()
            assertEquals("https://github.com/example/no-icon-mod", openedSourceUrl)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun installedCardShowsUninstallAndConfirmDialogTransitionsCardStatesCorrectly() {
        val installedItem = DownloadCatalogItem(
            id = "aic-win-latest",
            title = "AliceInCradle 0.30i",
            tags = listOf("0.30i"),
            sizeLabel = "500 MB",
            status = DownloadContentStatus.DOWNLOADED,
            version = "0.30i",
            categoryEnum = CatalogCategory.VANILLA_GAME,
            localFilePath = "/tmp/Download/AliceInCradle_ver030i.7z",
            isInstalled = true,
            installedPath = "/tmp/Games/0.30i-AliceInCradle"
        )
        val cardState = mutableStateOf(installedItem)
        val dialogState = mutableStateOf(UninstallDialogState())
        var deleteArchiveChosen: Boolean? = null
        var confirmClicked = false

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            controller.get().setContent {
                MaterialTheme {
                    DownloadCatalogRowCard(
                        item = cardState.value,
                        onDownloadClick = {},
                        onCancelDownload = {},
                        onOpenDownloadedFile = {},
                        onDetailClick = {},
                        onUninstallClick = { item ->
                            dialogState.value = UninstallDialogState(targetItem = item, deleteArchive = false)
                        }
                    )
                    if (dialogState.value.isDialogOpen) {
                        UninstallConfirmBody(
                            state = dialogState.value,
                            onDeleteArchiveChange = {
                                deleteArchiveChosen = it
                                dialogState.value = dialogState.value.copy(deleteArchive = it)
                            },
                            onConfirm = { confirmClicked = true },
                            onDismiss = { dialogState.value = UninstallDialogState() }
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("download_action_aic-win-latest").assertExists()
            composeRule.onNodeWithTag("download_uninstall_aic-win-latest").assertExists().performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithText("仅卸载游戏目录").assertExists()
            composeRule.onNodeWithText("删除已下载安装包").assertExists()
            composeRule.onNodeWithTag("uninstall_option_with_archive").performClick()
            composeRule.waitForIdle()
            assertEquals(true, deleteArchiveChosen)
            composeRule.onNodeWithText("确认卸载").performClick()
            assertTrue(confirmClicked)

            // Transition 1: kept archive -> install icon enabled and no uninstall button
            dialogState.value = UninstallDialogState()
            cardState.value = installedItem.copy(isInstalled = false, installedPath = null)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("download_action_aic-win-latest").assertExists()
            composeRule.onNodeWithTag("download_uninstall_aic-win-latest").assertDoesNotExist()

            // Transition 2: deleted archive -> download icon and no uninstall button
            cardState.value = installedItem.copy(
                status = DownloadContentStatus.AVAILABLE,
                localFilePath = null,
                isInstalled = false,
                installedPath = null
            )
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("download_action_aic-win-latest").assertExists()
            composeRule.onNodeWithTag("download_uninstall_aic-win-latest").assertDoesNotExist()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun cardMetadataUsesAuthorAndCategoryOnlyAndOmitsBlankFields() {
        assertEquals("橋野みずは · 原版游戏", formatDownloadAuthorAndType("橋野みずは", "原版游戏"))
        assertEquals("原版游戏", formatDownloadAuthorAndType("   ", "原版游戏"))
        assertEquals("橋野みずは", formatDownloadAuthorAndType("橋野みずは", null))
        assertEquals("", formatDownloadAuthorAndType("", ""))

        val full = DownloadCatalogItem(
            id = "game-beta",
            title = "Alice In Cradle",
            tags = emptyList(),
            sizeLabel = "500 MB",
            status = DownloadContentStatus.AVAILABLE,
            author = "橋野みずは",
            categoryEnum = CatalogCategory.VANILLA_GAME,
            channelEnum = CatalogChannel.BETA,
            componentRole = "non_visual_engine"
        )
        assertEquals("橋野みずは · 原版游戏", formatCatalogCardMetadata(full))

        val partial = DownloadCatalogItem(
            id = "mod-minimal",
            title = "Lite Mod",
            tags = emptyList(),
            sizeLabel = "10 KB",
            status = DownloadContentStatus.AVAILABLE,
            author = "   ",
            categoryEnum = CatalogCategory.MOD,
            channelEnum = CatalogChannel.UNKNOWN,
            rawChannel = "",
            componentRole = "unknown"
        )
        assertEquals("模组", formatCatalogCardMetadata(partial))
    }
}
