package com.rfandango.haku_x

import android.content.Context
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.util.Log
import com.rfandango.haku_x.data.AppPrefs
import java.io.File
import java.io.IOException

/** Optional startup work. Any discovery, download or installation failure leaves startup usable. */
object RetroAppGpuInstaller {
  fun install(context: Context, requested: Uri?, automatic: Boolean): String? = try {
    GpuDriverHelper.init(context)
    if (requested != null) {
      add(context, requested)
      context.getString(R.string.retro_gpu_installed)
    } else {
      val prefs = context.getSharedPreferences(AppPrefs.NAME, Context.MODE_PRIVATE)
      if (!automatic) throw IOException("No driver URI supplied")
      if (prefs.getBoolean("retroapp_gpu_installed", false) ||
          GpuDriverHelper.getActiveDriver() != null || !GpuDriverHelper.supportsCustomDriverLoading()) {
        null
      } else {
        val model = renderer().orEmpty()
        val adreno = GpuDriverHelper.isAdreno()
        val list = RetroAppServices.config(if (adreno) "gpuItemsConfig" else "gpuArmItemsConfig")
        val modelNumber = Regex("(?i)(?:Adreno[^0-9]*|Mali[- ]*|Immortalis[- ]*)([A-Z]?[0-9]+)")
          .find(model)?.groupValues?.get(1)
        val items = (0 until list.length()).map { list.getJSONObject(it) }
        // Prefer a model-specific package. Generic Turnip packages are only for Adreno;
        // ARM packages require an explicit model match (G52/G57/G615 etc. are incompatible).
        val exact = modelNumber?.let { number -> items.firstOrNull {
          Regex("(?i)(?<![A-Z0-9])${Regex.escape(number)}(?![A-Z0-9])")
            .containsMatchIn(it.optString("title") + " " + it.optString("description"))
        } }
        val selected = exact ?: if (adreno) items.firstOrNull {
          !Regex("(?i)(?:Adreno[^0-9]*|Mali[- ]*|Immortalis[- ]*)[A-Z]?[0-9]+")
            .containsMatchIn(it.optString("title") + " " + it.optString("description"))
        } else null
        if (selected == null) null else {
          val file = File(context.cacheDir, "retroapp-gpu.zip")
          try {
            RetroAppServices.download(RetroAppServices.assetUrl(selected.getString("url")), file)
            add(context, Uri.fromFile(file))
            // Record success only. A failed package can be retried on a later launch.
            prefs.edit().putBoolean("retroapp_gpu_installed", true).apply()
            context.getString(R.string.retro_gpu_installed)
          } finally {
            file.delete()
          }
        }
      }
    }
  } catch (e: Exception) {
    Log.w("RetroAppGPU", "Optional driver installation failed; continuing startup", e)
    context.getString(R.string.retro_gpu_failed)
  }

  private fun add(context: Context, uri: Uri) {
    val result = GpuDriverHelper.addDriver(context, uri)
    if (result.error != null || result.driver == null) throw IOException("Driver installation failed: ${result.error}")
  }

  private fun renderer(): String? {
    val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    if (display == EGL14.EGL_NO_DISPLAY) return null
    val version = IntArray(2)
    if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null
    var context = EGL14.EGL_NO_CONTEXT
    var surface = EGL14.EGL_NO_SURFACE
    try {
      val configs = arrayOfNulls<EGLConfig>(1)
      val count = IntArray(1)
      val attributes = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
        EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
      if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) || count[0] == 0) return null
      context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
        intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
      if (context == EGL14.EGL_NO_CONTEXT) return null
      surface = EGL14.eglCreatePbufferSurface(display, configs[0],
        intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
      if (surface == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(display, surface, surface, context)) return null
      return GLES20.glGetString(GLES20.GL_RENDERER)
    } finally {
      EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
      if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
      if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
      EGL14.eglTerminate(display)
    }
  }
}
