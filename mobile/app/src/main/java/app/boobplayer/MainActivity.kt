package app.boobplayer

import android.Manifest
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.LifecycleResumeEffect

class App : Application() {
    override fun onCreate() { super.onCreate(); Player.start(this) }
}

// The desktop player's colours
val COLOURS = darkColorScheme(
    background = Color(0xFF0D0E12), surface = Color(0xFF14151A), surfaceContainer = Color(0xFF14151A),
    surfaceVariant = Color(0xFF20222B), surfaceContainerHighest = Color(0xFF272833),
    primary = Color(0xFFF3F4F6), onPrimary = Color(0xFF0D0E12),
    secondaryContainer = Color(0xFF32343F), onSecondaryContainer = Color.White,
    onBackground = Color(0xFFF3F4F6), onSurface = Color(0xFFF3F4F6), onSurfaceVariant = Color(0xFF9CA3AF),
    outline = Color(0xFF3B3E4D), outlineVariant = Color(0xFF262732),
)

class MainActivity : ComponentActivity() {
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setOnAudioFocusChangeListener { if (it < 0) Player.pause() }
            .build()
    }
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = Player.pause()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        setContent {
            MaterialTheme(COLOURS) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    var allowed by remember { mutableStateOf(canRead()) }
                    LifecycleResumeEffect(Unit) { allowed = canRead(); onPauseOrDispose { } }
                    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { allowed = canRead() }
                    var folder by rememberSaveable { mutableStateOf<String?>(null) } // kept while the player is open
                    val playing = Player.item != null || opened
                    LaunchedEffect(Player.closed) { if (Player.closed) leave() }
                    LaunchedEffect(playing) { immersive(playing) }
                    when {
                        playing -> {
                            BackHandler { leave() }
                            LaunchedEffect(Player.portrait) {
                                requestedOrientation = if (Player.portrait) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            }
                            LaunchedEffect(Player.passthrough) {
                                @Suppress("DEPRECATION")
                                window.colorMode = if (Player.passthrough) ActivityInfo.COLOR_MODE_HDR else ActivityInfo.COLOR_MODE_DEFAULT
                            }
                            PlayerScreen(window, audio, ::leave)
                        }
                        !allowed -> PermissionScreen {
                            if (Build.VERSION.SDK_INT >= 30)
                                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                            else ask.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
                        }
                        else -> BrowserScreen(folder) { folder = it }
                    }
                }
            }
        }
        if (state == null) handle(intent)
    }

    /** A document opened from another app, which has no entry in the queue. */
    private var opened by mutableStateOf(false)

    private fun handle(i: Intent?) {
        val uri = i?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        opened = true
        Player.openUri(uri)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handle(intent) }

    private fun leave() {
        opened = false
        Player.stop()
        audio.abandonAudioFocusRequest(focus)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
    }

    private fun immersive(on: Boolean) {
        if (on) {
            audio.requestAudioFocus(focus)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.run {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (on) hide(WindowInsets.Type.systemBars()) else show(WindowInsets.Type.systemBars())
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (on) android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION else 0
        }
    }

    private fun canRead() =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    override fun onStop() { super.onStop(); Player.pause() }

    override fun onDestroy() { unregisterReceiver(unplugged); super.onDestroy() }
}
