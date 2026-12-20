package com.rfandango.haku_x

import android.content.res.Resources
import android.os.LocaleList
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Service selection follows the phone, independently of the app's UI locale. */
object RetroAppServices {
  fun systemLocale(): Locale = Resources.getSystem().configuration.locales.let {
    if (it.isEmpty) LocaleList.getDefault()[0] else it[0]
  }

  fun isSimplifiedChinese(): Boolean {
    val locale = systemLocale()
    return locale.language == "zh" && (locale.script == "Hans" ||
      (locale.script.isEmpty() && locale.country !in setOf("TW", "HK", "MO")))
  }

  val apiBase: String get() = if (isSimplifiedChinese()) "https://mpgame.lxyong.com/api"
    else "https://retroapp.rwemulator.com/retroapp"
  val cdnBase: String get() = if (isSimplifiedChinese()) "https://cdn.lxyong.com"
    else "https://cdn.rwemulator.com"

  fun assetUrl(value: String): String {
    val uri = android.net.Uri.parse(value)
    return when (uri.host) {
      "cdn.lxyong.com", "cdn.rwemulator.com" -> cdnBase + (uri.encodedPath ?: "") +
        (uri.encodedQuery?.let { "?$it" } ?: "")
      null -> cdnBase + "/" + value.trimStart('/')
      else -> value
    }
  }

  private fun connection(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
    connectTimeout = 8000
    readTimeout = 15000
    if (URL(url).protocol != "https") throw IOException("HTTPS required")
  }

  fun config(key: String): org.json.JSONArray {
    val conn = connection("$apiBase/app/config?key=$key")
    try {
      if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
      val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
      val body = conn.inputStream.bufferedReader().use { reader ->
        val text = StringBuilder()
        val buffer = CharArray(4096)
        while (true) {
          if (android.os.SystemClock.elapsedRealtime() > deadline) throw IOException("Config request timed out")
          val count = reader.read(buffer)
          if (count < 0) break
          if (text.length + count > 2 * 1024 * 1024) throw IOException("Config response too large")
          text.append(buffer, 0, count)
        }
        text.toString()
      }
      val data = JSONObject(body).get("data")
      return if (data is org.json.JSONArray) data else org.json.JSONArray(data.toString())
    } finally {
      conn.disconnect()
    }
  }

  /** Only a complete response replaces a cached file; a failed attempt is always removed. */
  fun download(url: String, target: File, maxDurationMs: Long = 60_000, progress: (Long, Long) -> Unit = { _, _ -> }) {
    val temp = File(target.parentFile, target.name + ".download")
    val conn = connection(url)
    try {
      if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
      val expected = conn.contentLengthLong
      var count = 0L
      val deadline = android.os.SystemClock.elapsedRealtime() + maxDurationMs
      conn.inputStream.use { input ->
        temp.outputStream().use { output ->
          val buffer = ByteArray(64 * 1024)
          while (true) {
            if (android.os.SystemClock.elapsedRealtime() > deadline) throw IOException("Download timed out")
            if (Thread.currentThread().isInterrupted) throw IOException("Download cancelled")
            val n = input.read(buffer)
            if (n < 0) break
            output.write(buffer, 0, n)
            count += n
            progress(count, expected)
          }
        }
      }
      if (count == 0L || (expected >= 0 && count != expected)) throw IOException("Incomplete download")
      if (!temp.renameTo(target)) throw IOException("Cannot save ${target.name}")
    } finally {
      conn.disconnect()
      temp.delete()
    }
  }
}
