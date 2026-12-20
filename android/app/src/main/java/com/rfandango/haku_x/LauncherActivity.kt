package com.rfandango.haku_x

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.XboxDisc
import com.rfandango.haku_x.ui.settings.GameSettingsScreen
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.SaveStateStore
import com.rfandango.haku_x.data.Storage
import com.rfandango.haku_x.data.hdd.Dashboard
import com.rfandango.haku_x.input.InputCapture
import com.rfandango.haku_x.ui.HakuXApp
import com.rfandango.haku_x.ui.theme.AppTheme
import com.rfandango.haku_x.ui.theme.HakuXTheme
import com.rfandango.haku_x.ui.theme.appInDarkTheme
import java.io.File

/**
 * RetroApp's entry point. Permission and native HDD initialization finish before
 * console locale setup, optional GPU installation, and dispatch to Compose or the core.
 */
class LauncherActivity : ComponentActivity() {
  private var initializing: Job? = null
  private var status by mutableStateOf("")
  private var failed by mutableStateOf(false)
  private var routed = false
  private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
    afterPermission()
  }
  private val legacyPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
    afterPermission()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // RetroApp uses ACTION_MAIN for its settings routes, and ACTION_VIEW for games.
    // A launcher icon has no route/game payload; exit before asking for permissions or touching storage.
    if (!isExternalRequest()) {
      finishAndRemoveTask()
      return
    }
    AppTheme.load(this)
    windowTheme(AppTheme.isDark(this))
    showStartup()
    if (hasStoragePermission()) initialize() else requestStoragePermission()
  }

  private fun route(): String? = intent.getStringExtra(EXTRA_ROUTE)?.trim()

  private fun isExternalRequest(): Boolean =
    !(intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) &&
      (route() in setOf(ROUTE_SETTINGS, ROUTE_GAME_SETTINGS, ROUTE_INSTALL_GPU) || intent.data != null ||
        !intent.getStringExtra(EXTRA_GAME_PATH).isNullOrBlank() || !intent.getStringExtra("rom_path").isNullOrBlank())

  private fun hasStoragePermission(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
    Environment.isExternalStorageManager()
  else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

  private fun requestStoragePermission() {
    failed = false
    status = getString(R.string.retro_permission)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      try {
        permission.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
          Uri.parse("package:$packageName")))
      } catch (_: android.content.ActivityNotFoundException) {
        try {
          permission.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        } catch (_: android.content.ActivityNotFoundException) {
          failed = true
        }
      }
    } else {
      legacyPermission.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
    }
  }

  private fun afterPermission() {
    if (hasStoragePermission()) initialize() else {
      status = getString(R.string.retro_permission)
      failed = true
    }
  }

  private fun showStartup() {
    setContent {
      HakuXTheme(appInDarkTheme()) {
        BackHandler { finish() }
        Surface(Modifier.fillMaxSize()) {
          Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Text(status)
            Spacer(Modifier.height(16.dp))
            if (failed) Button(onClick = {
              if (hasStoragePermission()) initialize() else requestStoragePermission()
            }) { Text(stringResource(R.string.retro_retry)) }
            else CircularProgressIndicator()
          }
        }
      }
    }
  }

  private fun initialize() {
    if (initializing?.isActive == true || routed) return
    failed = false
    status = getString(R.string.retro_initializing)
    initializing = lifecycleScope.launch {
      try {
        val requestRoute = route()
        val driverUri = if (requestRoute == ROUTE_INSTALL_GPU) intent.data else null
        val notice = withContext(Dispatchers.IO) {
          XboxSystemInitializer.startupLock.withLock {
            XboxSystemInitializer.initialize(this@LauncherActivity) { message ->
              runOnUiThread { status = message }
            }
            // Language/region are set only after permission and successful initialization.
            RetroAppGpuInstaller.install(this@LauncherActivity,
              requested = driverUri, automatic = requestRoute != ROUTE_INSTALL_GPU)
          }
        }
        notice?.let { Toast.makeText(this@LauncherActivity, it, Toast.LENGTH_LONG).show() }
        routeInitialized()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "RetroApp initialization failed", e)
        routed = false
        status = getString(R.string.retro_init_failed, e.message.orEmpty())
        failed = true
      }
    }
  }

  private suspend fun routeInitialized() {
    routed = true
    if (route() == null && launchExternal()) return
    if (route() == ROUTE_GAME_SETTINGS) {
      val uri = externalGame()
      val path = intent.getStringExtra(EXTRA_GAME_RELATIVE_PATH) ?: intent.getStringExtra(EXTRA_GAME_PATH)
      val key = withContext(Dispatchers.IO) {
        uri?.let { XboxDisc.open(this@LauncherActivity, it) { disc ->
          GameOverrides.gameKey(disc.titleId, disc.version, path)
        } }
      } ?: GameOverrides.gameKey(0, 0, path)
      val title = intent.getStringExtra(EXTRA_GAME_TITLE) ?: path?.substringAfterLast('/').orEmpty()
      setContent {
        HakuXTheme(appInDarkTheme()) {
          BackHandler { finish() }
          GameSettingsScreen(key, title, onBack = { finish() })
        }
      }
      return
    }
    showApp()
  }

  private fun showApp() {
    val prefs = AppPrefs(this)
    // Insignia's setup started the Setup Assistant or the dashboard, now closed: it opens again
    val openInsignia = prefs.insigniaWizardResume.also { if (it) prefs.insigniaWizardResume = false }

    AppTheme.load(this)
    var windowDark = AppTheme.isDark(this)
    windowTheme(windowDark)
    setContent {
      val dark = appInDarkTheme()
      if (dark != windowDark) {
        SideEffect {
          windowDark = dark
          windowTheme(dark)
        }
      }
      HakuXTheme(dark) {
        HakuXApp(
          needsMigration = false,
          needsSetup = false,
          initialScreen = if (route() == ROUTE_INSTALL_GPU) "gpu_driver" else "settings",
          onExit = { finish() },
          onLaunchGame = { game: Game ->
            Log.i(TAG, "launch: path=${game.relativePath} uri=${game.uri} size=${game.sizeBytes}")
            Storage.persistPermission(this, game.uri)
            startCore(game.uri, game.relativePath, game.title, launchedExternally = true)
          },
          onLaunchState = { game: Game, store: SaveStateStore, slot: Int ->
            Log.i(TAG, "launch: path=${game.relativePath} into savestate slot $slot")
            Storage.persistPermission(this, game.uri)
            /* the state's frame on screen while the core starts (NativeCoreActivity holds it) */
            val held = RelaunchActivity.heldFrame(this)
            runCatching { store.thumb(slot).copyTo(held, overwrite = true) }.onFailure { held.delete() }
            startCore(game.uri, game.relativePath, game.title, launchedExternally = true,
                      state = store.state(slot).absolutePath)
          },
          onLaunchDashboard = {
            Log.i(TAG, "launch: the dashboard")
            /* not remembered as the last game: no disc */
            startActivity(Intent(this, NativeCoreActivity::class.java)
              .putExtra(NativeCoreActivity.EXTRA_DVD_URI, Dashboard.URI)
              .putExtra(EXTRA_LAUNCHED_EXTERNALLY, true))
            finish()
          },
          onLaunchSetup = { uri: Uri ->
            Log.i(TAG, "launch: $uri (Insignia's setup)")
            /* not a library game: not remembered as the last one */
            startActivity(Intent(this, NativeCoreActivity::class.java)
              .putExtra(NativeCoreActivity.EXTRA_DVD_URI, uri.toString())
              .putExtra(EXTRA_LAUNCHED_EXTERNALLY, true))
            finish()
          },
          openInsignia = openInsignia,
        )
      }
    }
  }

  /** The system bars' icons and the window behind Compose, light or dark as the app's theme is. */
  private fun windowTheme(dark: Boolean) {
    val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
    window.setBackgroundDrawable(ColorDrawable(if (dark) DARK_WINDOW else Color.WHITE))
  }

  /** The core runs in its own process; this one is done until the next launch. */
  private fun startCore(
    uri: Uri,
    relativePath: String?,
    title: String?,
    launchedExternally: Boolean,
    state: String? = null,
  ) {
    AppPrefs(this).rememberLaunch(uri, relativePath, title)
    startActivity(Intent(this, NativeCoreActivity::class.java).apply {
      putExtra(NativeCoreActivity.EXTRA_DVD_URI, uri.toString())
      putExtra(EXTRA_LAUNCHED_EXTERNALLY, launchedExternally)
      if (state != null) putExtra(NativeCoreActivity.EXTRA_LOADSTATE, state)
      /* a frontend's: the game alone in the app's task (a library left in it
       * goes), so that what's under it when it closes is the frontend */
      if (launchedExternally) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    })
    finish()
  }

  /* A frontend's launch while the library is open (singleTop). */
  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    if (!isExternalRequest()) {
      finishAndRemoveTask()
      return
    }
    // A previous request is never allowed to route a newer one midway through initialization.
    if (initializing?.isActive == true) {
      recreate()
      return
    }
    routed = false
    showStartup()
    if (hasStoragePermission()) initialize() else requestStoragePermission()
  }

  /** The game a frontend asked for, straight to the core; false: none asked. */
  private fun launchExternal(): Boolean {
    val external = externalGame() ?: return false
    Storage.persistPermission(this, external, write = false)
    startCore(external, intent.getStringExtra(EXTRA_GAME_RELATIVE_PATH) ?: intent.getStringExtra(EXTRA_GAME_PATH),
      intent.getStringExtra(EXTRA_GAME_TITLE), launchedExternally = true)
    return true
  }

  private fun externalGame(): Uri? {
    intent?.data?.let { return it }
    val path = intent?.getStringExtra(EXTRA_GAME_PATH) ?: intent?.getStringExtra("rom_path") ?: return null
    if (path.startsWith("content://") || path.startsWith("file://")) return Uri.parse(path)
    val file = File(path)
    return Uri.fromFile(file)
  }

  /* Controllers' events to the controller settings first (InputCapture). */
  override fun dispatchKeyEvent(event: KeyEvent): Boolean =
    InputCapture.dispatch(event) || super.dispatchKeyEvent(event)

  override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
    InputCapture.dispatch(event) || super.dispatchGenericMotionEvent(event)

  companion object {
    const val EXTRA_ROUTE = "com.rfandango.haku_x.extra.ROUTE"
    const val EXTRA_GAME_PATH = "com.rfandango.haku_x.extra.GAME_PATH"
    const val EXTRA_GAME_TITLE = "com.rfandango.haku_x.extra.GAME_TITLE"
    const val EXTRA_GAME_RELATIVE_PATH = "com.rfandango.haku_x.extra.GAME_RELATIVE_PATH"
    const val ROUTE_SETTINGS = "settings"
    const val ROUTE_GAME_SETTINGS = "game_settings"
    const val ROUTE_INSTALL_GPU = "install_gpu"
    private const val TAG = "hakuX-library"
    /** The dark theme's background (ui/theme Theme.kt), behind Compose. */
    private const val DARK_WINDOW = 0xFF121212.toInt()
    /** Set when a frontend launched the game (no library to go back to). */
    const val EXTRA_LAUNCHED_EXTERNALLY = "launched_externally"
  }
}
