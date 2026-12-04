package com.aliceincradle.launcher.runtime

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies Android SDK & manifest compatibility for Path A (targetSdk = 28 with compileSdk = 34)
 * so Android 10+ devices permit executing Bionic Wine / wineserver binaries unpacked inside app filesDir
 * while retaining full Android 14 compile-time APIs and native library extraction.
 */
class TargetSdkAndManifestCompatTest {

    private fun locateAppModuleDir(): File {
        val candidates = listOf(
            File(".").canonicalFile,
            File("app").canonicalFile,
            File("client/android/app").canonicalFile
        )
        return candidates.firstOrNull { File(it, "build.gradle.kts").isFile && File(it, "src/main/AndroidManifest.xml").isFile }
            ?: error("Unable to locate Android :app module directory from ${File(".").canonicalPath}")
    }

    @Test
    fun buildGradleTargetsApi28WhileCompilingWithApi34AndLegacyJniPackaging() {
        val gradleFile = File(locateAppModuleDir(), "build.gradle.kts")
        val content = gradleFile.readText()

        assertTrue("compileSdk must remain 34", Regex("""compileSdk\s*=\s*34\b""").containsMatchIn(content))
        assertTrue("minSdk must remain 24", Regex("""minSdk\s*=\s*24\b""").containsMatchIn(content))
        assertTrue("targetSdk must be 28 for app_data_file exec compatibility", Regex("""targetSdk\s*=\s*28\b""").containsMatchIn(content))
        assertFalse("targetSdk must not be 34", Regex("""targetSdk\s*=\s*34\b""").containsMatchIn(content))
        assertTrue("jniLibs legacy packaging must stay enabled", Regex("""useLegacyPackaging\s*=\s*true\b""").containsMatchIn(content))
        assertTrue("arm64-v8a ABI filter must stay configured", content.contains("\"arm64-v8a\""))
    }

    @Test
    fun androidManifestRetainsExtractNativeLibsPermissionsAndIsolatedGameProcess() {
        val manifestFile = File(locateAppModuleDir(), "src/main/AndroidManifest.xml")
        val xml = manifestFile.readText()

        assertTrue("extractNativeLibs must stay true", xml.contains("android:extractNativeLibs=\"true\""))
        assertTrue("INTERNET permission required", xml.contains("android.permission.INTERNET"))
        assertTrue("ACCESS_NETWORK_STATE permission required", xml.contains("android.permission.ACCESS_NETWORK_STATE"))
        assertTrue("FileProvider required for native log sharing", xml.contains("androidx.core.content.FileProvider"))
        assertTrue("GameDisplayActivity must run in :game process", xml.contains("android:process=\":game\""))
        assertFalse("Manifest must not hardcode targetSdkVersion override", xml.contains("android:targetSdkVersion"))
    }
}
