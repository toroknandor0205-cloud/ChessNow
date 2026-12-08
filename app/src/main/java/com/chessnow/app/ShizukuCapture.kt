package com.chessnow.app

import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream

/**
 * Capture the full screen via Shizuku shell `screencap -p`.
 * Shell UID can include FLAG_SECURE windows (rated chess.com games).
 */
object ShizukuCapture {

    fun isAvailable(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            false
        }
    }

    fun isRunning(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (_: Exception) {
            false
        }
    }

    fun hasPermission(): Boolean {
        return try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Returns a screenshot bitmap, or null on failure.
     * Must be called off the main thread.
     */
    fun capture(): Bitmap? {
        if (!isAvailable()) return null
        return try {
            // Shizuku runs as shell (UID 2000) or root — can see FLAG_SECURE layers
            @Suppress("DEPRECATION")
            val process = Shizuku.newProcess(
                arrayOf("screencap", "-p"),
                null,
                null
            ) ?: return null

            val out = ByteArrayOutputStream()
            process.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
            // Drain stderr so process can exit
            try { process.errorStream.readBytes() } catch (_: Exception) {}
            val code = try { process.waitFor() } catch (_: Exception) { -1 }
            val bytes = out.toByteArray()
            if (code != 0 || bytes.isEmpty()) return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}
