package com.aliceincradle.launcher.display

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.aliceincradle.launcher.logging.AppLogger
import java.util.concurrent.atomic.AtomicReference

data class GameDisplayLaunchParams(
    val displayKind: String = "",
    val framebufferPath: String = "",
    val displaySocketPath: String = "",
    val inputSocketPath: String = "",
    val sessionId: String = "",
    val transport: String = ""
) {
    fun usesDacDisplay(): Boolean = displaySocketPath.isNotBlank()

    fun resolvedTransport(): String = when {
        transport.isNotBlank() -> transport
        displaySocketPath.isNotBlank() -> com.aliceincradle.launcher.runtime.RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC
        framebufferPath.isNotBlank() -> com.aliceincradle.launcher.runtime.RuntimeDisplayDescriptor.TRANSPORT_SHM_FB
        else -> ""
    }
}

/**
 * Isolated `:game` process fullscreen activity hosting the game [SurfaceView],
 * multi-touch DAC input forwarding via [DisplayViewportMapper], and a collapsible overlay bar.
 */
class GameDisplayActivity : ComponentActivity() {

    private val currentViewport = AtomicReference(DisplayViewportRect(0f, 0f, 1280f, 720f))
    private val activeTouchClientRef = AtomicReference<DacTouchInputClient?>(null)
    private val launchParamsState = mutableStateOf(GameDisplayLaunchParams())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        GameCrashLogStore.installUncaughtHandler(cacheDir, ":game")
        launchParamsState.value = parseLaunchParams(intent)

        setContent {
            val params by launchParamsState
            val touchClient = remember(params.inputSocketPath) {
                if (params.inputSocketPath.isNotBlank()) {
                    DacTouchInputClient(params.inputSocketPath) { msg ->
                        AppLogger.w(TAG, msg)
                    }
                } else {
                    null
                }
            }
            DisposableEffect(touchClient) {
                activeTouchClientRef.set(touchClient)
                onDispose {
                    activeTouchClientRef.compareAndSet(touchClient, null)
                    runCatching { touchClient?.close() }.onFailure { t ->
                        AppLogger.w(TAG, "Error closing DacTouchInputClient", t)
                    }
                }
            }

            MaterialTheme {
                GameDisplayScreen(
                    displayKind = params.displayKind,
                    framebufferPath = params.framebufferPath,
                    displaySocketPath = params.displaySocketPath,
                    inputSocketPath = params.inputSocketPath,
                    sessionId = params.sessionId,
                    transport = params.transport,
                    currentViewportRef = currentViewport,
                    touchClient = touchClient,
                    onStopGame = {
                        sendBroadcast(
                            Intent(ACTION_STOP_GAME).setPackage(packageName)
                        )
                        finish()
                    }
                )
            }
        }
        window.decorView.post { enableImmersiveFullscreen() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        launchParamsState.value = parseLaunchParams(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enableImmersiveFullscreen()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_BACK &&
            code != KeyEvent.KEYCODE_HOME &&
            code != KeyEvent.KEYCODE_VOLUME_UP &&
            code != KeyEvent.KEYCODE_VOLUME_DOWN &&
            code != KeyEvent.KEYCODE_VOLUME_MUTE &&
            code != KeyEvent.KEYCODE_POWER
        ) {
            val client = activeTouchClientRef.get()
            val mapped = DacInputEvent.fromKeyEvent(event, launchParamsState.value.sessionId)
            if (client != null && mapped != null) {
                client.enqueue(mapped)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun enableImmersiveFullscreen() {
        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val decorView = window.decorView
            val controller = WindowInsetsControllerCompat(window, decorView)
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed enabling immersive fullscreen", t)
        }
    }

    companion object {
        private const val TAG = "AICL_GAME_DISPLAY"
        const val ACTION_STOP_GAME = "com.aliceincradle.launcher.action.STOP_GAME"
        const val EXTRA_DISPLAY_KIND = "extra_display_kind"
        const val EXTRA_FRAMEBUFFER_PATH = "extra_framebuffer_path"
        const val EXTRA_DISPLAY_SOCKET_PATH = "extra_display_socket_path"
        const val EXTRA_INPUT_SOCKET_PATH = "extra_input_socket_path"
        const val EXTRA_SESSION_ID = "extra_session_id"
        const val EXTRA_TRANSPORT = "extra_transport"

        fun createIntent(
            context: Context,
            displayKind: String?,
            framebufferPath: String?,
            inputSocketPath: String?,
            sessionId: String,
            displaySocketPath: String? = null,
            transport: String? = null
        ): Intent = Intent(context, GameDisplayActivity::class.java).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            putExtra(EXTRA_DISPLAY_KIND, displayKind.orEmpty())
            putExtra(EXTRA_FRAMEBUFFER_PATH, framebufferPath.orEmpty())
            putExtra(EXTRA_DISPLAY_SOCKET_PATH, displaySocketPath.orEmpty())
            putExtra(EXTRA_INPUT_SOCKET_PATH, inputSocketPath.orEmpty())
            putExtra(EXTRA_SESSION_ID, sessionId)
            putExtra(EXTRA_TRANSPORT, transport.orEmpty())
        }

        fun parseLaunchParams(intent: Intent?): GameDisplayLaunchParams = GameDisplayLaunchParams(
            displayKind = intent?.getStringExtra(EXTRA_DISPLAY_KIND).orEmpty(),
            framebufferPath = intent?.getStringExtra(EXTRA_FRAMEBUFFER_PATH).orEmpty(),
            displaySocketPath = intent?.getStringExtra(EXTRA_DISPLAY_SOCKET_PATH).orEmpty(),
            inputSocketPath = intent?.getStringExtra(EXTRA_INPUT_SOCKET_PATH).orEmpty(),
            sessionId = intent?.getStringExtra(EXTRA_SESSION_ID).orEmpty(),
            transport = intent?.getStringExtra(EXTRA_TRANSPORT).orEmpty()
        )
    }
}

@Composable
private fun GameDisplayScreen(
    displayKind: String,
    framebufferPath: String,
    displaySocketPath: String,
    inputSocketPath: String,
    sessionId: String,
    transport: String,
    currentViewportRef: AtomicReference<DisplayViewportRect>,
    touchClient: DacTouchInputClient?,
    onStopGame: () -> Unit
) {
    var surfaceHolder by remember { mutableStateOf<SurfaceHolder?>(null) }
    var hasRenderedFrame by remember(framebufferPath, displaySocketPath) { mutableStateOf(false) }
    var showOverlayLogs by remember { mutableStateOf(false) }
    var lastTouchDiag by remember { mutableStateOf("等待画面与触摸输入...") }
    var dacStats by remember(displaySocketPath) { mutableStateOf(DacDisplayStats()) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val latestTouchClient by rememberUpdatedState(touchClient)
    val latestSessionId by rememberUpdatedState(sessionId)

    DisposableEffect(surfaceHolder, displayKind, framebufferPath, displaySocketPath, sessionId) {
        val holder = surfaceHolder
        val source = if (holder != null && (displaySocketPath.isNotBlank() || framebufferPath.isNotBlank())) {
            DisplayFrameSourceFactory.createFromPath(
                displayKind = displayKind.ifBlank { null },
                framebufferPath = framebufferPath.ifBlank { null },
                isActive = true,
                displaySocketPath = displaySocketPath.ifBlank { null },
                sessionId = sessionId,
                onDacStatsChanged = { stats ->
                    mainHandler.post { dacStats = stats }
                }
            )
        } else {
            null
        }
        val renderer = if (holder != null && source != null) {
            GameDisplayRenderer(
                frameSource = source,
                onFirstFrameRendered = { info ->
                    mainHandler.post {
                        hasRenderedFrame = true
                        lastTouchDiag = "分辨率 ${info.width}x${info.height} | input=${if (inputSocketPath.isNotBlank()) "DAC" else "只读直显"}"
                    }
                },
                onViewportUpdated = { viewport ->
                    currentViewportRef.set(viewport)
                }
            ).also { it.start(holder) }
        } else {
            null
        }
        onDispose {
            renderer?.stop()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .testTag("game_process_surface"),
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            surfaceHolder = holder
                            currentViewportRef.set(
                                DisplayViewportRect(0f, 0f, width.toFloat().coerceAtLeast(1f), height.toFloat().coerceAtLeast(1f))
                            )
                        }

                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                            surfaceHolder = holder
                            if (!hasRenderedFrame && width > 0 && height > 0) {
                                currentViewportRef.set(DisplayViewportRect(0f, 0f, width.toFloat(), height.toFloat()))
                            }
                        }

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            if (surfaceHolder === holder) {
                                surfaceHolder = null
                            }
                        }
                    })
                    setOnTouchListener { view, motionEvent ->
                        val viewport = currentViewportRef.get()
                        val events = DacInputEvent.fromMotionEvent(
                            event = motionEvent,
                            viewport = viewport,
                            sessionId = latestSessionId
                        )
                        if (events.isNotEmpty()) {
                            val first = events.first()
                            lastTouchDiag = "${first.type} ptr=${first.pointerId} (${String.format("%.3f", first.normX)}, ${String.format("%.3f", first.normY)})"
                            events.forEach { ev -> latestTouchClient?.enqueue(ev) }
                        }
                        if (motionEvent.actionMasked == MotionEvent.ACTION_UP) {
                            view.performClick()
                        }
                        true
                    }
                }
            }
        )

        if (!hasRenderedFrame) {
            val waitText = when {
                displaySocketPath.isNotBlank() ->
                    "正在等待 Bionic DAC 帧缓冲... (${dacStats.state.name}, frames=${dacStats.frameCount})"
                framebufferPath.isNullOrBlank() -> "未指定显示源路径"
                else -> "正在连接 Xvfb 帧缓冲: $framebufferPath"
            }
            Text(
                text = waitText,
                color = Color.White.copy(alpha = 0.78f),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(16.dp)
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                color = Color.Black.copy(alpha = 0.65f),
                shape = RoundedCornerShape(10.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    IconButton(
                        onClick = { showOverlayLogs = !showOverlayLogs },
                        modifier = Modifier.testTag("game_overlay_toggle_logs")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = if (showOverlayLogs) "收起状态" else "显示状态",
                            tint = Color.White
                        )
                    }
                    IconButton(
                        onClick = onStopGame,
                        modifier = Modifier.testTag("game_overlay_stop_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Stop,
                            contentDescription = "停止游戏",
                            tint = Color(0xFFFF8A80)
                        )
                    }
                }
            }

            if (showOverlayLogs) {
                Surface(
                    color = Color.Black.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.widthIn(max = 360.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "进程: :game | transport=${transport.ifBlank { if (displaySocketPath.isNotBlank()) "ahb-dac" else "xvfb-fbdir" }} | session=${sessionId.ifBlank { "default" }}",
                            color = Color.White,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                        )
                        if (displaySocketPath.isNotBlank()) {
                            Text(
                                text = "dac=${dacStats.state.name} frames=${dacStats.frameCount} (${dacStats.width}x${dacStats.height}) msg=${dacStats.lastMessageType}",
                                color = Color(0xFF80DEEA),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                            )
                        } else {
                            Text(
                                text = "fb=$framebufferPath",
                                color = Color.White.copy(alpha = 0.85f),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                            )
                        }
                        Text(
                            text = lastTouchDiag,
                            color = Color(0xFFA5D6A7),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                        )
                    }
                }
            }
        }
    }
}
