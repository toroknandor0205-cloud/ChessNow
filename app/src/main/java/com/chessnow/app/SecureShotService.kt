package com.chessnow.app

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

/**
 * Runs in Shizuku's process (shell uid 2000). Captures FLAG_SECURE via
 * DisplayCapture (setCaptureSecureLayers / setSecureLayersAllowed).
 */
class SecureShotService : ISecureShot.Stub() {

    @Volatile private var pending: ByteArray? = null
    @Volatile private var error = ""

    override fun destroy() {
        try { System.exit(0) } catch (_: Throwable) { }
    }

    override fun capture(width: Int, height: Int): Int {
        pending = null
        error = ""
        val bitmap: Bitmap? = try {
            DisplayCapture.capture(width, height)
        } catch (t: Throwable) {
            error = describe(t)
            null
        }
        if (bitmap == null) {
            if (error.isBlank()) {
                error = DisplayCapture.lastError.ifBlank { "the system returned no frame" }
            }
            return -1
        }
        if (isBlack(bitmap)) {
            val notes = DisplayCapture.lastError
            error = buildString {
                append("secure still black via ")
                append(DisplayCapture.route.label)
                if (notes.isNotBlank()) {
                    append(" | ")
                    append(notes)
                }
            }.take(220)
            try { bitmap.recycle() } catch (_: Throwable) {}
            return -3
        }
        val bytes: ByteArray? = try {
            val out = ByteArrayOutputStream()
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) out.toByteArray() else null
        } catch (t: Throwable) {
            error = "could not encode the frame: " + describe(t)
            null
        } finally {
            try { bitmap.recycle() } catch (_: Throwable) { }
        }
        if (bytes == null || bytes.isEmpty()) return -2
        pending = bytes
        return bytes.size
    }

    override fun chunk(offset: Int, length: Int): ByteArray {
        val all = pending ?: return ByteArray(0)
        if (offset < 0 || offset >= all.size || length <= 0) return ByteArray(0)
        val end = minOf(all.size, offset + length)
        return all.copyOfRange(offset, end)
    }

    override fun lastError(): String = error

    private fun isBlack(b: Bitmap): Boolean {
        val w = b.width
        val h = b.height
        if (w < 32 || h < 32) return false
        var dark = 0
        var n = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val p = b.getPixel(x, y)
                if (((p shr 16) and 255) + ((p shr 8) and 255) + (p and 255) < 12) dark++
                n++
                x += w / 16
            }
            y += h / 32
        }
        return n > 0 && dark * 100 / n >= 85
    }

    private fun describe(t: Throwable): String {
        var e: Throwable? = t
        var guard = 0
        while (e?.cause != null && e.cause !== e && guard < 6) {
            e = e.cause
            guard++
        }
        val real = e ?: t
        val name = real.javaClass.simpleName
        val message = real.message
        return if (message.isNullOrBlank()) name else name + ": " + message
    }
}
