package com.chessnow.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream

/**
 * Runs under shell/root via Shizuku UserService.
 * Provides FLAG_SECURE-capable screencap.
 */
class ShellUserService : IShellService.Stub() {

    override fun destroy() {
        System.exit(0)
    }

    override fun screencap(): ByteArray? {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("screencap", "-p"))
            val out = ByteArrayOutputStream()
            process.inputStream.use { input ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
            try { process.errorStream.readBytes() } catch (_: Exception) {}
            val code = process.waitFor()
            val bytes = out.toByteArray()
            if (code != 0 || bytes.isEmpty()) null else bytes
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    companion object {
        fun decode(bytes: ByteArray?): Bitmap? {
            if (bytes == null || bytes.isEmpty()) return null
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
    }
}
