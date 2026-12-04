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
import org.junit.Assert.assertNotEquals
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
    fun logLevelsDefaultToInfoAcceptWarmAliasAndMapDistinctWineDebugValues() {
        val mgr = AiclSettingsManager()
        assertEquals(AiclLogLevel.INFO, mgr.current.logLevel)
        assertEquals("+all", AiclLogLevel.DEBUG.wineDebugValue)

        // All 4 levels map to distinct non-blank WINEDEBUG values
        val distinctWineDebug = AiclLogLevel.entries.map { it.wineDebugValue }.toSet()
        assertEquals(AiclLogLevel.entries.size, distinctWineDebug.size)
        assertTrue(distinctWineDebug.all { it.isNotBlank() })

        // Verify Warm alias maps to WARN
        assertEquals(AiclLogLevel.WARN, AiclLogLevel.fromKey("Warm"))
        assertEquals(AiclLogLevel.WARN, AiclLogLevel.fromKey("warm"))
        assertEquals(AiclLogLevel.WARN, mgr.setLogLevelByName("Warm"))
        assertEquals(AiclLogLevel.WARN, mgr.current.logLevel)

        assertEquals(AiclLogLevel.DEBUG, AiclLogLevel.fromKey("Debug"))
        assertEquals(AiclLogLevel.ERROR, AiclLogLevel.fromKey("Error"))
        assertEquals(AiclLogLevel.INFO, AiclLogLevel.fromKey("unknown_level"))
    }

    @Test
    fun customEnvValidatorRejectsUnsafeKeysAndAppliesOverridesInBox64SessionConfig() {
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
        mgr.setLogLevel(AiclLogLevel.DEBUG)

        // Reload from SharedPreferences to verify persistence
        val reloaded = AiclSettingsManager(ctx)
        assertEquals(AiclLogLevel.DEBUG, reloaded.current.logLevel)
        assertEquals("fps,memory", reloaded.current.customEnvVars["DXVK_HUD"])
        assertEquals("2", reloaded.current.customEnvVars["BOX64_DYNAREC_STRONGMEM"])

        // Verify Box64WineRuntimeBackend injects WINEDEBUG=+all and custom env vars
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
        assertEquals("+all", cfg.extraEnv["WINEDEBUG"])
        assertEquals("fps,memory", cfg.extraEnv["DXVK_HUD"])
        assertEquals("2", cfg.extraEnv["BOX64_DYNAREC_STRONGMEM"])

        // Explicit custom WINEDEBUG override must take precedence over logLevel default
        assertTrue(reloaded.upsertCustomEnvVar("WINEDEBUG", "+loaddll").isSuccess)
        val cfg2 = backend.buildSessionConfig(RuntimeLaunchRequest(gameDir, exe), sessionId = "s_env2")
        assertEquals("+loaddll", cfg2.extraEnv["WINEDEBUG"])
        assertNotEquals("+all", cfg2.extraEnv["WINEDEBUG"])
    }

    @Test
    fun rotatingFileSinkFiltersByLevelAndLogExportHelperStreamsToUriAndCreatesIntents() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = tempFolder.newFolder("log_files")
        val cacheDir = tempFolder.newFolder("log_cache")
        val paths = StoragePathProvider(filesDirProvider = { filesDir }, cacheDirProvider = { cacheDir })

        AppLogger.registerSink(RotatingFileLogSink(paths.appLogFile, maxBytes = 64 * 1024))
        AppLogger.applyConfig(LoggingConfig(minLevel = LogLevel.INFO))

        AppLogger.d("TEST_LOG", "debug-should-be-filtered")
        AppLogger.i("TEST_LOG", "info-should-be-written")
        AppLogger.applyConfig(LoggingConfig(minLevel = LogLevel.DEBUG))
        AppLogger.d("TEST_LOG", "debug-now-visible")

        val text = paths.appLogFile.readText(Charsets.UTF_8)
        assertFalse(text.contains("debug-should-be-filtered"))
        assertTrue(text.contains("info-should-be-written"))
        assertTrue(text.contains("debug-now-visible"))

        val exportables = LogExportHelper.listExportableLogFiles(paths)
        assertTrue(exportables.any { it.name == StoragePathProvider.APP_LOG_NAME })

        val createIntent = LogExportHelper.buildCreateDocumentIntent(paths.appLogFile.name)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, createIntent.action)
        assertEquals("text/plain", createIntent.type)
        assertEquals(StoragePathProvider.APP_LOG_NAME, createIntent.getStringExtra(Intent.EXTRA_TITLE))

        val exportUri = Uri.parse("content://com.aliceincradle.launcher.test/exported_aicl.log")
        val exportedBytes = ByteArrayOutputStream()
        Shadows.shadowOf(ctx.contentResolver).registerOutputStream(exportUri, exportedBytes)
        val writeRes = LogExportHelper.writeLogFileToUri(ctx, paths.appLogFile, exportUri)
        assertTrue("writeLogFileToUri failed: ${writeRes.exceptionOrNull()}", writeRes.isSuccess)
        assertTrue(exportedBytes.toString(Charsets.UTF_8.name()).contains("debug-now-visible"))

        // Missing source file must fail cleanly (no empty catch / silent success)
        val missing = File(filesDir, "does_not_exist.log")
        assertTrue(LogExportHelper.writeLogFileToUri(ctx, missing, exportUri).isFailure)
        assertTrue(LogExportHelper.buildShareLogIntent(ctx, missing).isFailure)
    }

    @Test
    fun settingsUiSwitchesLogLevelAddsAndDeletesCustomEnvAndExposesExportButtons() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("aicl_settings", Context.MODE_PRIVATE).edit().clear().commit()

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
            assertEquals(AiclLogLevel.INFO, vm.uiState.value.settings.logLevel)

            // Switch to Debug -> updates state and AppLogger level
            composeRule.onNodeWithTag("settings_log_level_debug").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(AiclLogLevel.DEBUG, vm.uiState.value.settings.logLevel)
            assertEquals(LogLevel.DEBUG, AppLogger.config.minLevel)

            // Verify native export icon buttons exist
            composeRule.onNodeWithTag("settings_log_export_save").performScrollTo().assertExists()
            composeRule.onNodeWithTag("settings_log_export_share").performScrollTo().assertExists()

            // Add custom env var via UI and then delete it
            composeRule.onNodeWithTag("settings_env_key_input").performScrollTo().performTextInput("DXVK_ASYNC")
            composeRule.onNodeWithTag("settings_env_value_input").performScrollTo().performTextInput("1")
            composeRule.onNodeWithTag("settings_env_add_button").performScrollTo().performClick()
            composeRule.waitForIdle()

            assertEquals("1", vm.uiState.value.settings.customEnvVars["DXVK_ASYNC"])
            // Scroll the lower card into view so the newly added env row sits cleanly above the transient Snackbar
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
