package com.aliceincradle.launcher.data

import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.brand.BrandAssetProvider
import com.aliceincradle.launcher.ui.MainScreen
import com.aliceincradle.launcher.ui.MainTab
import com.aliceincradle.launcher.ui.MainViewModel
import com.aliceincradle.launcher.ui.MoreDestination
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
class AppUpdateCheckerAndAboutTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun aboutConfigRepositoryLoadsBundledAndSupportsOverrideAndVersionCompare() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val bundled = AboutConfigRepository.load(ctx)
        assertEquals("hazure/AICLauncher", bundled.repository.title)
        assertEquals("MIT", bundled.repository.licenseBadge)
        assertEquals(listOf("main", "dev", "nocheck_dev"), bundled.channels.map { it.id })

        // Verify override under filesDir/brand/about_config.json takes precedence
        val brandDir = File(ctx.filesDir, BrandAssetProvider.BRAND_DIR).apply { mkdirs() }
        val overrideFile = File(brandDir, AboutConfigRepository.OVERRIDE_FILE_NAME)
        try {
            overrideFile.writeText(
                """
                {
                  "repository": {
                    "title": "custom/AICLauncher-Fork",
                    "repoUrl": "https://example.invalid/custom/repo"
                  },
                  "update": {
                    "defaultChannelId": "dev",
                    "channels": [
                      {
                        "id": "dev",
                        "label": "Custom Dev",
                        "strategy": "RELEASE_PRERELEASE",
                        "endpointUrl": "https://example.invalid/releases"
                      }
                    ]
                  }
                }
                """.trimIndent(),
                Charsets.UTF_8
            )
            val loadedOverride = AboutConfigRepository.load(ctx)
            assertEquals("custom/AICLauncher-Fork", loadedOverride.repository.title)
            assertEquals("https://example.invalid/custom/repo", loadedOverride.repository.repoUrl)
            assertEquals("dev", loadedOverride.defaultChannelId)
            assertEquals(1, loadedOverride.channels.size)
        } finally {
            overrideFile.delete()
        }

        // Invalid JSON degrades cleanly to null / bundled default
        assertNull(AboutConfigRepository.parse("{not_valid_json"))

        // AICL semantic version comparisons
        assertTrue(AppVersionComparator.compare("0.1.3d", "0.1.3c") > 0)
        assertTrue(AppVersionComparator.compare("v0.1.4a", "0.1.3d") > 0)
        assertTrue(AppVersionComparator.compare("0.1.3d", "v0.1.3d") == 0)
        assertTrue(AppVersionComparator.compare("0.1.3d-beta", "0.1.3d") < 0)
        assertTrue(AppVersionComparator.compare("0.1.4a-dev", "0.1.3d") > 0)
        assertTrue(AppVersionComparator.compare("0.2.0", "0.1.9z") > 0)

        val (vName, vCode) = AppVersionComparator.extractVersionFromManifestText(
            """
            versionCode = 48
            versionName = "0.1.4a"
            """.trimIndent()
        )
        assertEquals("0.1.4a", vName)
        assertEquals(48L, vCode)
    }

    @Test
    fun updateCheckerCoversMainDevNocheckDevChannelsAndNetworkDegradation() = runBlocking {
        val config = AboutConfigRepository.defaultConfig()
        val mainChannel = config.resolveChannel("main")
        val devChannel = config.resolveChannel("dev")
        val nocheckChannel = config.resolveChannel("nocheck_dev")

        // 1. Main stable channel -> RELEASE_STABLE
        val mainNewerChecker = AppUpdateChecker(
            httpClient = UpdateHttpClient {
                UpdateHttpResponse(
                    200,
                    """
                    {
                      "tag_name": "v0.1.4a",
                      "name": "AICL 0.1.4a",
                      "prerelease": false,
                      "draft": false,
                      "html_url": "https://github.com/hazure/AICLauncher/releases/tag/v0.1.4a",
                      "published_at": "2026-12-02T01:00:00Z",
                      "body": "正式版发布说明",
                      "assets": [
                        { "name": "AICL-v0.1.4a.apk", "browser_download_url": "https://github.com/hazure/AICLauncher/releases/download/v0.1.4a/AICL.apk" }
                      ]
                    }
                    """.trimIndent()
                )
            },
            ioDispatcher = Dispatchers.Unconfined
        )
        val mainRes = mainNewerChecker.checkUpdate(mainChannel, "0.1.3d", 47L, config.repository)
        assertEquals(UpdateCheckPhase.UPDATE_AVAILABLE, mainRes.phase)
        assertEquals("v0.1.4a", mainRes.latestVersionLabel)
        assertEquals("https://github.com/hazure/AICLauncher/releases/download/v0.1.4a/AICL.apk", mainRes.downloadUrl)

        val mainSameRes = mainNewerChecker.checkUpdate(mainChannel, "0.1.4a", 48L, config.repository)
        assertEquals(UpdateCheckPhase.UP_TO_DATE, mainSameRes.phase)

        val mainNoReleaseChecker = AppUpdateChecker(
            httpClient = UpdateHttpClient { UpdateHttpResponse(404, """{"message":"Not Found"}""") },
            ioDispatcher = Dispatchers.Unconfined
        )
        val main404 = mainNoReleaseChecker.checkUpdate(mainChannel, "0.1.3d", 47L, config.repository)
        assertEquals(UpdateCheckPhase.UP_TO_DATE, main404.phase)

        // 2. Dev channel -> RELEASE_PRERELEASE ignores newer formal release & picks pre-release
        val devChecker = AppUpdateChecker(
            httpClient = UpdateHttpClient {
                UpdateHttpResponse(
                    200,
                    """
                    [
                      { "tag_name": "v9.9.9", "prerelease": false, "draft": false, "html_url": "https://example.invalid/main" },
                      { "tag_name": "v0.2.0-draft", "prerelease": true, "draft": true, "html_url": "https://example.invalid/draft" },
                      {
                        "tag_name": "v0.1.4a-dev",
                        "name": "Dev Preview",
                        "prerelease": true,
                        "draft": false,
                        "html_url": "https://github.com/hazure/AICLauncher/releases/tag/v0.1.4a-dev",
                        "body": "测试版预发布",
                        "assets": []
                      }
                    ]
                    """.trimIndent()
                )
            },
            ioDispatcher = Dispatchers.Unconfined
        )
        val devRes = devChecker.checkUpdate(devChannel, "0.1.3d", 47L, config.repository)
        assertEquals(UpdateCheckPhase.UPDATE_AVAILABLE, devRes.phase)
        assertEquals("v0.1.4a-dev", devRes.latestVersionLabel)
        assertEquals("https://github.com/hazure/AICLauncher/releases/tag/v0.1.4a-dev", devRes.downloadUrl)

        // 3. Nocheck_dev channel -> BRANCH_COMMIT checks latest commit + version manifest
        val nocheckNewerChecker = AppUpdateChecker(
            httpClient = UpdateHttpClient { url ->
                if (url.contains("/commits/")) {
                    UpdateHttpResponse(
                        200,
                        """
                        {
                          "sha": "abcdef1234567890",
                          "html_url": "https://github.com/hazure/AICLauncher/commit/abcdef1234567890",
                          "commit": {
                            "message": "feat(about): add update channels\n\ndetails",
                            "committer": { "date": "2026-12-01T15:00:00Z" }
                          }
                        }
                        """.trimIndent()
                    )
                } else {
                    UpdateHttpResponse(
                        200,
                        """
                        versionCode = 48
                        versionName = "0.1.4a"
                        """.trimIndent()
                    )
                }
            },
            ioDispatcher = Dispatchers.Unconfined
        )
        val nocheckNewer = nocheckNewerChecker.checkUpdate(nocheckChannel, "0.1.3d", 47L, config.repository)
        assertEquals(UpdateCheckPhase.UPDATE_AVAILABLE, nocheckNewer.phase)
        assertEquals("abcdef1", nocheckNewer.commitShortSha)
        assertEquals("v0.1.4a", nocheckNewer.latestVersionLabel)
        assertTrue(nocheckNewer.summary?.contains("feat(about): add update channels") == true)

        val nocheckCurrent = nocheckNewerChecker.checkUpdate(nocheckChannel, "0.1.4a", 48L, config.repository)
        assertEquals(UpdateCheckPhase.UP_TO_DATE, nocheckCurrent.phase)
        assertEquals("abcdef1", nocheckCurrent.commitShortSha)

        // 4. Graceful degradation on IO failure, HTTP 403 rate limit, and malformed JSON (no crash)
        val ioErrChecker = AppUpdateChecker(
            httpClient = UpdateHttpClient { throw IOException("Network unreachable") },
            ioDispatcher = Dispatchers.Unconfined
        )
        val ioErr = ioErrChecker.checkUpdate(mainChannel, "0.1.3d", 47L, config.repository)
        assertEquals(UpdateCheckPhase.ERROR, ioErr.phase)
        assertTrue(ioErr.errorMessage?.contains("Network unreachable") == true)

        val rateLimitChecker = AppUpdateChecker(
            httpClient = UpdateHttpClient { UpdateHttpResponse(403, "API rate limit exceeded") },
            ioDispatcher = Dispatchers.Unconfined
        )
        val rateErr = rateLimitChecker.checkUpdate(nocheckChannel, "0.1.3d", 47L, config.repository)
        assertEquals(UpdateCheckPhase.ERROR, rateErr.phase)
        assertTrue(rateErr.errorMessage?.contains("403") == true)

        val badJsonChecker = AppUpdateChecker(
            httpClient = UpdateHttpClient { UpdateHttpResponse(200, "<<not json>>") },
            ioDispatcher = Dispatchers.Unconfined
        )
        val jsonErr = badJsonChecker.checkUpdate(devChannel, "0.1.3d", 47L, config.repository)
        assertEquals(UpdateCheckPhase.ERROR, jsonErr.phase)
    }

    @Test
    fun viewModelPersistsChannelSelectionUpdatesStateFlowAndRepoCopyWorksInUi() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = SharedPrefsUpdateChannelStore(ctx)
        store.saveSelectedChannelId("main")

        var simulateFailure = false
        val mockChecker = AppUpdateChecker(
            httpClient = UpdateHttpClient { url ->
                if (simulateFailure) throw IOException("timeout")
                when {
                    url.contains("/commits/") -> UpdateHttpResponse(
                        200,
                        """{"sha":"9528b12ff","html_url":"https://github.com/hazure/AICLauncher/commit/9528b12ff","commit":{"message":"chore: same ver"}}"""
                    )
                    url.contains("build.gradle.kts") -> UpdateHttpResponse(404, "")
                    url.contains("per_page=") -> UpdateHttpResponse(
                        200,
                        """[{"tag_name":"v0.9.0-beta","prerelease":true,"draft":false,"html_url":"https://github.com/hazure/AICLauncher/releases/tag/v0.9.0-beta","body":"Beta build"}]"""
                    )
                    else -> UpdateHttpResponse(200, """{"tag_name":"v0.1.0","prerelease":false,"draft":false}""")
                }
            },
            ioDispatcher = Dispatchers.Unconfined
        )

        val vm1 = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            autoFetchCatalog = false,
            updateCheckerOverride = mockChecker
        )
        vm1.attachContext(ctx)
        assertEquals("main", vm1.uiState.value.aboutPage.selectedChannelId)

        // Select dev channel -> persisted across VM recreation
        vm1.selectUpdateChannel("dev")
        assertEquals("dev", vm1.uiState.value.aboutPage.selectedChannelId)
        assertEquals("dev", store.loadSelectedChannelId())

        val vm2 = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            autoFetchCatalog = false,
            updateCheckerOverride = mockChecker
        )
        vm2.attachContext(ctx)
        assertEquals("dev", vm2.uiState.value.aboutPage.selectedChannelId)

        // UI interaction on About subpage
        vm2.selectTab(MainTab.MORE)
        vm2.openMoreDestination(MoreDestination.ABOUT)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            controller.get().setContent {
                MaterialTheme {
                    MainScreen(viewModel = vm2)
                }
            }
            composeRule.waitForIdle()

            // Trigger check on persisted Dev channel -> shows UPDATE_AVAILABLE + download button
            composeRule.onNodeWithTag("about_check_update_button").performClick()
            composeRule.waitForIdle()
            assertEquals(UpdateCheckPhase.UPDATE_AVAILABLE, vm2.uiState.value.aboutPage.updateState.phase)
            composeRule.onNodeWithText("发现新版本：v0.9.0-beta").assertExists()
            composeRule.onNodeWithTag("about_update_download_button").assertExists()

            // Switch to Nocheck_dev channel & verify commit up-to-date status
            composeRule.onNodeWithTag("update_channel_nocheck_dev").performClick()
            composeRule.waitForIdle()
            assertEquals("nocheck_dev", vm2.uiState.value.aboutPage.selectedChannelId)
            assertEquals(UpdateCheckPhase.IDLE, vm2.uiState.value.aboutPage.updateState.phase)

            composeRule.onNodeWithTag("about_check_update_button").performClick()
            composeRule.waitForIdle()
            assertEquals(UpdateCheckPhase.UP_TO_DATE, vm2.uiState.value.aboutPage.updateState.phase)
            composeRule.onNodeWithText("当前已是最新").assertExists()

            // Simulate network error -> shows degraded error banner cleanly
            simulateFailure = true
            composeRule.onNodeWithTag("about_check_update_button").performClick()
            composeRule.waitForIdle()
            assertEquals(UpdateCheckPhase.ERROR, vm2.uiState.value.aboutPage.updateState.phase)
            composeRule.onNodeWithTag("about_update_status_box").assertExists()

            // Copy official repository URL
            composeRule.onNodeWithTag("about_repo_copy_button").performScrollTo().performClick()
            composeRule.waitForIdle()
            val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            assertEquals(
                "https://github.com/hazure/AICLauncher",
                clipboard.primaryClip?.getItemAt(0)?.text?.toString()
            )
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
