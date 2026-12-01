@file:Suppress("DEPRECATION")

package com.llamaport.app.phone

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Display captures have no pixel-owner API. Reject ambiguous geometry before capture, then require
 * local approval of the exact masked bytes (even a transient toast may not appear in getWindows()). */
internal data class LegacyFence(val width: Int, val height: Int, val crop: Rect, val mask: Rect, val windowId: Int)

@RequiresApi(30)
internal class PhoneCapture(private val service: AccessibilityService, private val reader: PhoneWindowReader) {
    fun legacyFence(target: PhoneScreen, overlay: Rect): LegacyFence? {
        if (target.surface != "app" || target.blocked || target.sensitive || !target.completeForCapture()) return null
        val display = service.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val size = Point().also(display::getRealSize)
        if (size.x < 200 || size.y < 200) return null
        val displayBox = Rect(0, 0, size.x, size.y)
        val margin = ceil(12 * service.resources.displayMetrics.density).toInt()
        return reader.windows { windows ->
            val app = windows.singleOrNull { it.type == AWindow.TYPE_APPLICATION } ?: return@windows null
            if (app.id != target.windowId || !app.isActive && !app.isFocused || app.isInPictureInPictureMode) return@windows null
            val bounds = app.rect()
            if (!displayBox.contains(bounds) || bounds.width() < size.x * 0.85 || bounds.height() < size.y * 0.80) return@windows null
            val crop = Rect(bounds)
            // System/cutout/gesture regions may be absent from accessibility windows (edge-to-edge).
            val safe = Rect(maxOf(margin, (size.x * .04).roundToInt()), maxOf(margin, (size.y * .10).roundToInt()),
                size.x - maxOf(margin, (size.x * .04).roundToInt()), size.y - maxOf(margin, (size.y * .10).roundToInt()))
            if (!crop.intersect(safe)) return@windows null
            var seenOverlay = false
            val fullOverlay = Rect(overlay)
            for (w in windows) {
                if (w.id == app.id) continue
                val rect = w.rect()
                when (w.type) {
                    AWindow.TYPE_ACCESSIBILITY_OVERLAY -> {
                        val r = w.root ?: return@windows null
                        val ours = try { r.packageName?.toString() == service.packageName } finally { r.recycle() }
                        if (seenOverlay || !ours || !Rect.intersects(rect, overlay)) return@windows null
                        seenOverlay = true
                        fullOverlay.union(rect)
                    }
                    AWindow.TYPE_SYSTEM -> {
                        // Vendor gesture strips are TYPE_SYSTEM windows owned by "gesture", not
                        // systemui. Only the structural edge test matters: a thin strip flush with
                        // a display edge can be cropped around, anything else still fails closed.
                        if (rect.isEmpty || !displayBox.contains(rect)) return@windows null
                        when (systemBarEdge(size.x, size.y, rect.left, rect.top, rect.right, rect.bottom)) {
                            PhoneBarEdge.TOP -> crop.top = maxOf(crop.top, rect.bottom + margin)
                            PhoneBarEdge.BOTTOM -> crop.bottom = minOf(crop.bottom, rect.top - margin)
                            PhoneBarEdge.LEFT -> crop.left = maxOf(crop.left, rect.right + margin)
                            PhoneBarEdge.RIGHT -> crop.right = minOf(crop.right, rect.left - margin)
                            null -> return@windows null
                        }
                    }
                    else -> return@windows null // IME, split divider, magnification, PiP, unknown overlays.
                }
            }
            if (!seenOverlay || crop.width() < 120 || crop.height() < 120) return@windows null
            LegacyFence(size.x, size.y, crop, fullOverlay.apply { inset(-margin, -margin) }, target.windowId)
        }
    }

    suspend fun read(windowId: Int, fence: LegacyFence?): PhoneImage? = withTimeoutOrNull(4_000) {
        suspendCancellableCoroutine { cont ->
            val callback = object : AccessibilityService.TakeScreenshotCallback {
                override fun onFailure(errorCode: Int) { cont.resume(null) }
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    val image = screenshot.hardwareBuffer.use { buffer ->
                        if (!cont.isActive || buffer.width <= 0 || buffer.height <= 0 || buffer.width.toLong() * buffer.height > 13_000_000L ||
                            (fence != null && (buffer.width != fence.width || buffer.height != fence.height))) null
                        else runCatching {
                            val hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace) ?: return@runCatching null
                            try { render(hardware, fence) } finally { hardware.recycle() }
                        }.getOrNull()
                    }
                    if (!cont.isActive) image?.bytes?.fill(0)
                    cont.resume(image)
                }
            }
            val executor = Dispatchers.Default.asExecutor()
            try {
                if (Build.VERSION.SDK_INT >= 34) service.takeScreenshotOfWindow(windowId, executor, callback)
                else if (fence != null) service.takeScreenshot(Display.DEFAULT_DISPLAY, executor, callback)
                else cont.resume(null)
            } catch (_: RuntimeException) { cont.resume(null) }
        }
    }

    private fun render(hardware: Bitmap, fence: LegacyFence?): PhoneImage? {
        val src = fence?.crop ?: Rect(0, 0, hardware.width, hardware.height)
        val scale = minOf(1f, 960f / maxOf(src.width(), src.height()))
        val out = Bitmap.createBitmap(maxOf(1, (src.width() * scale).roundToInt()), maxOf(1, (src.height() * scale).roundToInt()), Bitmap.Config.ARGB_8888)
        try {
            val full = hardware.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            val canvas = Canvas(out)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            try { canvas.drawBitmap(full, src, Rect(0, 0, out.width, out.height), paint) } finally { full.recycle() }
            var masked: RectF? = null
            if (fence != null) {
                val clipped = Rect(fence.mask)
                if (clipped.intersect(src)) {
                    val mx = out.width.toFloat() / src.width(); val my = out.height.toFloat() / src.height()
                    masked = RectF((clipped.left-src.left)*mx-2, (clipped.top-src.top)*my-2, (clipped.right-src.left)*mx+2, (clipped.bottom-src.top)*my+2)
                    paint.color = Color.BLACK; canvas.drawRect(masked, paint)
                }
            }
            // A blank/secure result is an unavailable observation, never an invitation to retry by another API.
            var first: Int? = null; var varies = false
            for (x in 1..12) for (y in 1..12) {
                val px = x * (out.width - 1) / 13; val py = y * (out.height - 1) / 13
                if (masked?.contains(px.toFloat(), py.toFloat()) == true) continue
                val c = out.getPixel(px, py)
                if (first == null) first = c else if (c != first) varies = true
            }
            if (!varies) return null
            val data = ByteArrayOutputStream()
            if (!out.compress(Bitmap.CompressFormat.JPEG, 73, data) || data.size() !in 1..480 * 1024) return null
            return PhoneImage("image/jpeg", data.toByteArray())
        } finally { out.recycle() }
    }
}
