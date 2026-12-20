package com.rfandango.haku_x

import android.content.Context
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.data.hdd.DiskImage
import com.rfandango.haku_x.data.hdd.HddStore
import com.rfandango.haku_x.data.hdd.XboxHdd
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.zip.ZipFile

/** Import the old distribution's HDD into the new core's directory format, once. */
object XboxSystemInitializer {
  val startupLock = kotlinx.coroutines.sync.Mutex()
  fun initialize(context: Context, phase: (String) -> Unit) {
    for (dir in listOf(AppStoragePaths.systemXboxDir(), AppStoragePaths.romsDir())) {
      if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create ${dir.name}")
    }
    val store = HddStore(context)
    val root = store.root
    val marker = File(root, ".retroapp_initialized")
    val existing = !marker.isFile && root.isDirectory && root.walkTopDown().any {
      it.isFile && it.name != marker.name && !it.name.endsWith(".tmp")
    }
    // Never replace a native console already holding the user's data.
    if (!marker.isFile && !existing) {
      val zip = AppStoragePaths.zipFile()
      val image = File(AppStoragePaths.systemXboxDir(), "hdd.img")
        .takeIf { it.isFile && it.length() > 0 }
        ?: File(AppStoragePaths.systemXboxDir(), "xbox_hdd.qcow2").takeIf { it.isFile && it.length() > 0 }
      val stage = File(store.native, "retroapp-install")
      stage.deleteRecursively()
      check(stage.mkdirs()) { "Cannot create initialization folder" }
      try {
        val source = image ?: run {
          if (!zip.isFile) {
            phase(context.getString(R.string.retro_downloading))
            RetroAppServices.download("${RetroAppServices.cdnBase}/static/xbox/xbox.zip", zip, maxDurationMs = 15 * 60_000L) { done, total ->
              if (total > 0) phase(context.getString(R.string.retro_download_progress, (done * 100 / total).toInt()))
            }
          }
          phase(context.getString(R.string.retro_initializing))
          val disk = File(stage, "hdd.img")
          try {
            ZipFile(zip).use { archive ->
              val entry = archive.entries().asSequence().firstOrNull {
                !it.isDirectory && it.name.substringAfterLast('/') in setOf("xbox_hdd.qcow2", "hdd.img")
              } ?: throw IOException("No Xbox HDD in package")
              archive.getInputStream(entry).use { input -> disk.outputStream().use { input.copyTo(it) } }
            }
          } catch (e: IOException) {
            // A malformed cached archive must not make every retry fail forever.
            zip.delete()
            throw e
          }
          disk
        }
        phase(context.getString(R.string.retro_initializing))
        val imported = File(stage, "hdd").apply { mkdirs() }
        FileInputStream(source).channel.use { channel ->
          XboxHdd.import(DiskImage.open(channel), imported, XboxHdd.Progress { _, _, _ -> })
        }
        val oldEeprom = File(AppStoragePaths.systemXboxDir(), "eeprom.bin")
        if (oldEeprom.isFile && oldEeprom.length() == 256L) oldEeprom.copyTo(File(imported, "eeprom.bin"))
        File(imported, marker.name).writeText("1")
        // Remove only an empty directory skeleton, after a complete import is ready.
        if (root.exists() && (root.walkTopDown().any { it.isFile } || !root.deleteRecursively())) {
          throw IOException("HDD changed during initialization")
        }
        if (!imported.renameTo(root)) throw IOException("Cannot install Xbox HDD")
      } finally {
        stage.deleteRecursively()
      }
    }
    if (!root.isDirectory && !root.mkdirs()) throw IOException("Cannot create Xbox HDD")
    if (!marker.isFile) marker.writeText("1")
    val prefs = context.getSharedPreferences(AppPrefs.NAME, Context.MODE_PRIVATE)
    // Run only after permission and initialization; never change a later user selection.
    if (!prefs.getBoolean("retroapp_locale_initialized", false)) {
      val locale = RetroAppServices.systemLocale()
      val language = locale.language.takeIf { it in AppPrefs.XBOX_LANGUAGES } ?: "en"
      val region = when {
        locale.country in setOf("US", "CA", "MX", "BR") -> 1
        locale.language in setOf("ja", "zh", "ko") -> 2
        locale.country.isEmpty() && locale.language == "en" -> 1
        else -> 4
      }
      check(prefs.edit()
        .putString("console_language", prefs.getString("console_language", null)?.takeIf { it != AppPrefs.LANG_AUTO } ?: language)
        .putInt("console_region", region)
        .putBoolean("retroapp_locale_initialized", true)
        .putBoolean("setup_complete", true)
        .putBoolean("previous_version_migrated", true)
        .commit()) { "Cannot save console settings" }
    }
  }
}
