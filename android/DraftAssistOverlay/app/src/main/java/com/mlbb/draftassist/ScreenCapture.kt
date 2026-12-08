package com.mlbb.draftassist

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import java.io.ByteArrayOutputStream

/** Captures one frame, then releases the projection and all display resources. */
object ScreenCapture {
    fun capture(context: Context, resultCode: Int, resultData: Intent, done: (ByteArray?, String?) -> Unit) {
        val handler = Handler(Looper.getMainLooper())
        var projection: MediaProjection? = null
        var reader: ImageReader? = null
        var display: VirtualDisplay? = null
        var finished = false

        fun finish(bytes: ByteArray?, error: String?) {
            if (finished) return
            finished = true
            reader?.setOnImageAvailableListener(null, null)
            display?.release()
            reader?.close()
            projection?.stop()
            done(bytes, error)
        }

        try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val size = if (Build.VERSION.SDK_INT >= 30) {
                wm.maximumWindowMetrics.bounds.let { Point(it.width(), it.height()) }
            } else {
                @Suppress("DEPRECATION")
                Point().also { wm.defaultDisplay.getRealSize(it) }
            }
            val width = size.x
            val height = size.y
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            val manager = context.getSystemService(MediaProjectionManager::class.java)
            projection = manager.getMediaProjection(resultCode, resultData)
            val activeProjection = projection ?: throw IllegalStateException("Screen capture grant expired")
            activeProjection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    finish(null, "Screen capture was stopped")
                }
            }, handler)
            reader?.setOnImageAvailableListener({ source ->
                val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                var bytes: ByteArray? = null
                var failure: String? = null
                try {
                    val plane = image.planes[0]
                    val paddedWidth = width + (plane.rowStride - plane.pixelStride * width) / plane.pixelStride
                    val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                    padded.copyPixelsFromBuffer(plane.buffer)
                    val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
                    val scale = minOf(1f, 1280f / maxOf(width, height))
                    val output = if (scale < 1f) {
                        Bitmap.createScaledBitmap(cropped, (width * scale).toInt(), (height * scale).toInt(), true)
                    } else cropped
                    val stream = ByteArrayOutputStream()
                    output.compress(Bitmap.CompressFormat.JPEG, 82, stream)
                    bytes = stream.toByteArray()
                    if (output !== cropped) output.recycle()
                    cropped.recycle()
                    padded.recycle()
                } catch (ex: Exception) {
                    failure = ex.message ?: "Unable to read screen image"
                } finally {
                    image.close()
                }
                finish(bytes, failure)
            }, handler)
            display = activeProjection.createVirtualDisplay(
                "DraftAssistScan", width, height, context.resources.configuration.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, handler
            )
            handler.postDelayed({ finish(null, "Screen capture timed out") }, 5000)
        } catch (ex: Exception) {
            finish(null, ex.message ?: "Screen capture failed")
        }
    }
}
