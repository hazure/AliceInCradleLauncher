package com.aliceincradle.launcher.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.StateFlow

/**
 * Lifecycle-aware StateFlow collector that pauses collection when the lifecycle drops below
 * [minActiveState] (default [Lifecycle.State.STARTED]) to prevent background recomposition & leaks.
 */
@Composable
fun <T> StateFlow<T>.collectAsStateWithLifecycle(
    lifecycleOwner: LifecycleOwner = LocalLifecycleOwner.current,
    minActiveState: Lifecycle.State = Lifecycle.State.STARTED
): State<T> = produceState(initialValue = value, key1 = this, key2 = lifecycleOwner, key3 = minActiveState) {
    lifecycleOwner.lifecycle.repeatOnLifecycle(minActiveState) {
        collect { latest ->
            value = latest
        }
    }
}
