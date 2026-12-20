package com.rfandango.haku_x

import android.os.Environment
import java.io.File

/** Shared paths use Android's primary volume for the current user. */
object AppStoragePaths {
  @Suppress("DEPRECATION")
  fun sharedStorageRoot(): File = Environment.getExternalStorageDirectory()
  fun rootDir() = File(sharedStorageRoot(), "rwEmulator")
  fun systemXboxDir() = File(rootDir(), "system/xbox")
  fun romsDir() = File(rootDir(), "roms/xbox")
  fun zipFile() = File(systemXboxDir(), "xbox.zip")
}
