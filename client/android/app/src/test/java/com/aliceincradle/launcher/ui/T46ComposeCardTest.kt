package com.aliceincradle.launcher.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.data.CatalogCategory
import com.aliceincradle.launcher.data.CatalogChannel
import com.aliceincradle.launcher.data.CatalogOriginType
import com.aliceincradle.launcher.data.CatalogSourceType
import com.aliceincradle.launcher.data.DownloadCatalogItem
import com.aliceincradle.launcher.data.DownloadContentStatus
import org.junit.Assert.assertEquals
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
            composeRule.onNodeWithText("下载").assertExists().performClick()
            assertEquals("mod-no-icon", downloadTriggeredId)

            composeRule.onNodeWithText("查看详情").assertExists().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("软件版权：MIT").assertExists()
            composeRule.onNodeWithText("复制哈希").assertExists()
            composeRule.onNodeWithText("打开来源页").assertExists().performClick()
            assertEquals("https://github.com/example/no-icon-mod", openedSourceUrl)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
