package com.aliceincradle.launcher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import com.aliceincradle.launcher.data.AgreementManager
import com.aliceincradle.launcher.data.AiclThemeMode
import com.aliceincradle.launcher.ui.AgreementScreen
import com.aliceincradle.launcher.ui.AiclTypography
import com.aliceincradle.launcher.ui.MainScreen
import com.aliceincradle.launcher.ui.MainViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val viewModel = ViewModelProvider(this)[MainViewModel::class.java]
        viewModel.attachContext(applicationContext)
        val agreementManager = AgreementManager(applicationContext)

        setContent {
            val hasAgreed by agreementManager.isAgreed.collectAsState(initial = agreementManager.isAgreedSync())
            val uiState by viewModel.uiState.collectAsState()
            val systemDark = isSystemInDarkTheme()
            val isDarkTheme = when (uiState.settings.themeMode) {
                AiclThemeMode.SYSTEM -> systemDark
                AiclThemeMode.DARK -> true
                AiclThemeMode.LIGHT -> false
            }
            MaterialTheme(
                colorScheme = if (isDarkTheme) darkColorScheme() else lightColorScheme(),
                typography = AiclTypography
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    if (!hasAgreed) {
                        AgreementScreen(
                            onAgree = { agreementManager.saveAgreed() },
                            onExit = { finish() }
                        )
                    } else {
                        MainScreen(viewModel = viewModel)
                    }
                }
            }
        }
    }
}
