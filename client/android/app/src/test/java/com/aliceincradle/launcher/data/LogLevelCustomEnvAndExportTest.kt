package com.aliceincradle.launcher.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.logging.AppLogger
import com.aliceincradle.launcher.logging.LogExportHelper
import com.aliceincradle.launcher.logging.LogLevel
import com.aliceincradle.launcher.logging.LoggingConfig
import com.aliceincradle.launcher.logging.RotatingFileLogSink
import com.aliceincradle.launcher.logging.WineLogRotator
import com.aliceincradle.launcher.runtime.Box64WineRuntimeBackend
import com.aliceincradle.launcher.runtime.RuntimeLaunchRequest
import com.aliceincradle.launcher.ui.MainScreen
import com.aliceincradle.launcher.ui.MainTab
import com.aliceincradle.launcher.ui.MainViewModel
import com.aliceincradle.launcher.ui.MoreDestination
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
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
class LogLevelCustomEnvAndExportTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @After
    fun tearDown() {
        AppLogger.unregisterSink(RotatingFileLogSink.SINK_ID)
        AppLogger.applyConfig(LoggingConfig(minLevel = LogLevel.INFO))
    }

    @Test
    fun wineLogRotatorPerformsReverseIndexRotationAndEnforcesRetentionCap() {
        val logsDir = tempFolder.newFolder("wine_logs")

        fun runLaunch(payload: String) {
            val fresh = WineLogRotator.rotateBeforeLaunch(logsDir).getOrThrow()
            assertEquals(StoragePathProvider.WINE_LOG_NAME, fresh.name)
            fresh.writeText(payload)
        }

        runLaunch("session-1")
        assertEquals("session-1", File(logsDir, "wine.log").readText())

        runLaunch("session-2")
        assertEquals("session-2", File(logsDir, "wine.log").readText())
        assertEquals("session-1", File(logsDir, "wine.1.log").readText())

        runLaunch("session-3")
        assertEquals("session-3", File(logsDir, "wine.log").readText())
        assertEquals("session-2", File(logsDir, "wine.1.log").readText())
        assertEquals("session-1", File(logsDir, "wine.2.log").readText())

        runLaunch("session-4")
        assertEquals("session-4", File(logsDir, "wine.log").readText())
        assertEquals("session-3", File(logsDir, "wine.1.log").readText())
        assertEquals("session-2", File(logsDir, "wine.2.log").readText())
        assertEquals("session-1", File(logsDir, "wine.3.log").readText())

        runLaunch("session-5")
        assertEquals("session-5", File(logsDir, "wine.log").readText())
        assertEquals("session-4", File(logsDir, "wine.1.log").readText())
        assertEquals("session-3", File(logsDir, "wine.2.log").readText())
        assertEquals("session-2", File(logsDir, "wine.3.log").readText())
        assertFalse(File(logsDir, "wine.4.log").exists())
        assertFalse(File(logsDir, "aicl.log").exists())
    }

    @Test
    fun customEnvValidatorRejectsUnsafeKeysAndControlsWineDebugWithoutPresetOverride() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("aicl_settings", Context.MODE_PRIVATE).edit().clear().commit()

        val mgr = AiclSettingsManager(ctx)
        assertTrue(mgr.upsertCustomEnvVar("", "1").isFailure)
        assertTrue(mgr.upsertCustomEnvVar("123BAD", "1").isFailure)
        assertTrue(mgr.upsertCustomEnvVar("BAD-KEY", "1").isFailure)
        assertTrue(mgr.upsertCustomEnvVar("LD_PRELOAD", "/tmp/x.so").isFailure)
        assertTrue(mgr.upsertCustomEnvVar("FEX_ROOTFS", "/tmp/rootfs").isFailure)
        assertTrue(mgr.upsertCustomEnvVar("PROOT_TMP_DIR", "/tmp").isFailure)
        assertTrue(mgr.upsertCustomEnvVar("DXVK_HUD", "fps\nnewline").isFailure)
        assertTrue(mgr.upsertCustomEnvVar("DXVK_HUD", "   ").isFailure)

        assertTrue(mgr.upsertCustomEnvVar("DXVK_HUD", "fps,memory").isSuccess)
        assertTrue(mgr.upsertCustomEnvVar("BOX64_DYNAREC_STRONGMEM", "2").isSuccess)

        val reloaded = AiclSettingsManager(ctx)
        assertEquals("fps,memory", reloaded.current.customEnvVars["DXVK_HUD"])
        assertEquals("2", reloaded.current.customEnvVars["BOX64_DYNAREC_STRONGMEM"])

        val filesDir = tempFolder.newFolder("env_files")
        val cacheDir = tempFolder.newFolder("env_cache")
        val paths = StoragePathProvider(filesDirProvider = { filesDir }, cacheDirProvider = { cacheDir })
        val gameDir = tempFolder.newFolder("env_game")
        val exe = File(gameDir, "AliceInCradle.exe").apply { writeText("MZ") }

        val backend = Box64WineRuntimeBackend(
            pathProvider = paths,
            settingsProvider = { reloaded.current }
        )
        val cfg = backend.buildSessionConfig(RuntimeLaunchRequest(gameDir, exe), sessionId = "s_env")
        // No preset WINEDEBUG injected when user did not configure custom WINEDEBUG
        assertNull(cfg.extraEnv["WINEDEBUG"])
        assertEquals("fps,memory", cfg.extraEnv["DXVK_HUD"])
        assertEquals("2", cfg.extraEnv["BOX64_DYNAREC_STRONGMEM"])

        // Custom WINEDEBUG passes through verbatim
        assertTrue(reloaded.upsertCustomEnvVar("WINEDEBUG", "+loaddll").isSuccess)
        val cfg2 = backend.buildSessionConfig(RuntimeLaunchRequest(gameDir, exe), sessionId = "s_env2")
        assertEquals("+loaddll", cfg2.extraEnv["WINEDEBUG"])
    }

    @Test
    fun wineLogExportAndSafeDeleteWorkWithinSandbox() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = tempFolder.newFolder("log_files")
        val cacheDir = tempFolder.newFolder("log_cache")
        val paths = StoragePathProvider(filesDirProvider = { filesDir }, cacheDirProvider = { cacheDir })

        AppLogger.registerSink(RotatingFileLogSink(paths.wineLogFile, maxBytes = 64 * 1024))
        AppLogger.applyConfig(LoggingConfig(minLevel = LogLevel.INFO))
        AppLogger.i("TEST_LOG", "wine-log-line")

        assertEquals("wine.log", paths.wineLogFile.name)
        val exportables = LogExportHelper.listExportableLogFiles(paths)
        assertTrue(exportables.any { it.name == StoragePathProvider.WINE_LOG_NAME })

        val createIntent = LogExportHelper.buildCreateDocumentIntent(paths.wineLogFile.name)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, createIntent.action)
        assertEquals("text/plain", createIntent.type)
        assertEquals(StoragePathProvider.WINE_LOG_NAME, createIntent.getStringExtra(Intent.EXTRA_TITLE))

        val exportUri = Uri.parse("content://com.aliceincradle.launcher.test/exported_wine.log")
        val exportedBytes = ByteArrayOutputStream()
        Shadows.shadowOf(ctx.contentResolver).registerOutputStream(exportUri, exportedBytes)
        val writeRes = LogExportHelper.writeLogFileToUri(ctx, paths.wineLogFile, exportUri)
        assertTrue("writeLogFileToUri failed: ${writeRes.exceptionOrNull()}", writeRes.isSuccess)
        assertTrue(exportedBytes.toString(Charsets.UTF_8.name()).contains("wine-log-line"))

        // Reject deleting files outside allowed log directories
        val outside = tempFolder.newFile("outside.log")
        assertTrue(LogExportHelper.deleteLogFile(paths, outside).isFailure)
        assertTrue(outside.exists())

        // Safely delete wine.log inside Logs dir
        assertTrue(LogExportHelper.deleteLogFile(paths, paths.wineLogFile).isSuccess)
        assertFalse(paths.wineLogFile.exists())
        assertTrue(LogExportHelper.listExportableLogFiles(paths).none { it.name == StoragePathProvider.WINE_LOG_NAME })
    }

    @Test
    fun settingsUiOmitsPresetLogLevelsDeletesWineLogAndManagesCustomEnv() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("aicl_settings", Context.MODE_PRIVATE).edit().clear().commit()
        val paths = StoragePathProvider(ctx)
        paths.logsDir.listFiles().orEmpty().forEach { it.delete() }
        paths.gameCrashLogFile.delete()
        paths.wineLogFile.writeText("sample wine runtime log\n")

        val vm = MainViewModel(ioDispatcher = Dispatchers.Unconfined, autoFetchCatalog = false)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            vm.attachContext(ctx)
            vm.selectTab(MainTab.MORE)
            vm.openMoreDestination(MoreDestination.SETTINGS)

            controller.get().setContent {
                MaterialTheme {
                    MainScreen(viewModel = vm)
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("settings_logging_env_card").performScrollTo().assertExists()

            // Preset log level buttons and fixed WINEDEBUG hint must NOT exist
            composeRule.onNodeWithTag("settings_log_level_debug").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_log_level_info").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_log_level_warn").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_log_level_error").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_log_winedebug_hint").assertDoesNotExist()

            // Export, Share, and Delete buttons exist alongside wine.log
            composeRule.onNodeWithTag("settings_log_selected_name").performScrollTo().assertExists()
            composeRule.onNodeWithTag("settings_log_export_save").performScrollTo().assertExists()
            composeRule.onNodeWithTag("settings_log_export_share").performScrollTo().assertExists()
            composeRule.onNodeWithTag("settings_log_delete").performScrollTo().assertExists().performClick()
            composeRule.waitForIdle()

            // Deleting the last log refreshes list to empty state
            assertFalse(paths.wineLogFile.exists())
            composeRule.onNodeWithTag("settings_log_empty_state").performScrollTo().assertExists()

            // Add custom env var via UI and then delete it
            composeRule.onNodeWithTag("settings_env_key_input").performScrollTo().performTextInput("DXVK_ASYNC")
            composeRule.onNodeWithTag("settings_env_value_input").performScrollTo().performTextInput("1")
            composeRule.onNodeWithTag("settings_env_add_button").performScrollTo().performClick()
            composeRule.waitForIdle()

            assertEquals("1", vm.uiState.value.settings.customEnvVars["DXVK_ASYNC"])
            composeRule.onNodeWithTag("settings_no_component_layout_card").performScrollTo()
            composeRule.onNodeWithTag("settings_env_row_DXVK_ASYNC").assertExists()

            composeRule.onNodeWithTag("settings_env_delete_DXVK_ASYNC").performClick()
            composeRule.waitForIdle()
            assertFalse("DXVK_ASYNC" in vm.uiState.value.settings.customEnvVars)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
