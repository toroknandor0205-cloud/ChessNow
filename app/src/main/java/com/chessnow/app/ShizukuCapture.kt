package com.chessnow.app

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Capture full screen via Shizuku (shell UID) — includes FLAG_SECURE / rated games.
 */
object ShizukuCapture {

    @Volatile private var shellService: IShellService? = null
    @Volatile private var binding = false

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName("com.chessnow.app", ShellUserService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("shell")
        .version(1)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            shellService = IShellService.Stub.asInterface(service)
            binding = false
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            binding = false
        }
    }

    fun isRunning(): Boolean = try { Shizuku.pingBinder() } catch (_: Exception) { false }

    fun hasPermission(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) { false }

    fun isAvailable(): Boolean = isRunning() && hasPermission()

    fun ensureBound() {
        if (!isAvailable()) return
        if (shellService != null) return
        if (binding) return
        binding = true
        try {
            Shizuku.bindUserService(userServiceArgs, connection)
        } catch (e: Exception) {
            binding = false
            e.printStackTrace()
        }
    }

    fun unbind() {
        try {
            Shizuku.unbindUserService(userServiceArgs, connection, true)
        } catch (_: Exception) {}
        shellService = null
    }

    /**
     * Off main thread. Prefer UserService; fall back to Shizuku.newProcess if present.
     */
    fun capture(): Bitmap? {
        if (!isAvailable()) return null

        // Try UserService path
        ensureBound()
        // Wait briefly for bind
        var tries = 0
        while (shellService == null && tries < 20) {
            try { Thread.sleep(50) } catch (_: Exception) {}
            tries++
        }
        val svc = shellService
        if (svc != null) {
            try {
                val bytes = svc.screencap()
                val bmp = ShellUserService.decode(bytes)
                if (bmp != null) return bmp
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        // Fallback: newProcess (may be removed in future Shizuku)
        return captureViaNewProcess()
    }

    private fun captureViaNewProcess(): Bitmap? {
        return try {
            val method = Shizuku::class.java.getMethod(
                "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
            )
            val process = method.invoke(null, arrayOf("screencap", "-p"), null, null) as? Process
                ?: return null
            val out = ByteArrayOutputStream()
            process.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
            try { process.errorStream.readBytes() } catch (_: Exception) {}
            val code = try { process.waitFor() } catch (_: Exception) { -1 }
            val bytes = out.toByteArray()
            if (code != 0 || bytes.isEmpty()) null
            else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}
