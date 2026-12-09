package com.chessnow.app

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Binds [SecureShotService] in Shizuku's shell process and asks for frames with
 * setCaptureSecureLayers(true). Plain screencap / MediaProjection stay black on rated.
 */
object ShizukuCapture {

    private const val CHUNK_BYTES = 192 * 1024
    const val PACKAGE_SHIZUKU = "moe.shizuku.privileged.api"

    @Volatile private var appContext: Context? = null
    @Volatile private var service: ISecureShot? = null
    @Volatile private var connectLatch: CountDownLatch? = null

    @Volatile var lastError: String = ""
        private set

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = if (binder == null) null else ISecureShot.Stub.asInterface(binder)
            connectLatch?.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun ctx(): Context? {
        appContext?.let { return it }
        return try {
            val at = Class.forName("android.app.ActivityThread")
            val app = at.getMethod("currentApplication").invoke(null) as? Context
            app?.applicationContext?.also { appContext = it }
        } catch (_: Throwable) {
            null
        }
    }

    fun isRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(): Boolean = try {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun isInstalled(): Boolean {
        val c = ctx() ?: return false
        return try {
            c.packageManager.getApplicationInfo(PACKAGE_SHIZUKU, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun isAvailable(): Boolean = isRunning() && hasPermission()

    fun report(): String = when {
        ctx() == null -> "Shizuku not initialized"
        !isInstalled() -> "Shizuku is not installed"
        !isRunning() -> "Shizuku installed but not running — start it"
        !hasPermission() -> "Grant Shizuku access in ChessNow"
        else -> "Shizuku ready (secure capture)"
    }

    /**
 * Off the main thread.
 * Uses display size from the shell process (wm size) by passing 0,0.
 * On failure, drops the binder and retries once so a stale user-service is replaced.
 */
    fun capture(): Bitmap? {
        val first = grab(0, 0, 10_000L)
        if (first != null) return first
        dropService()
        return grab(0, 0, 12_000L)
    }

    fun grab(width: Int, height: Int, timeoutMs: Long = 8_000L): Bitmap? {
        val api = serviceOrBind(timeoutMs) ?: return null
        return try {
            val total = api.capture(width, height)
            if (total <= 0) {
                lastError = api.lastError().takeIf { it.isNotBlank() }
                    ?: ("secure capture failed (code $total)")
                return null
            }
            val bytes = readAll(api, total) ?: run {
                if (lastError.isBlank()) lastError = "secure frame incomplete"
                return null
            }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bitmap == null) {
                lastError = "could not decode secure frame"
                null
            } else {
                lastError = ""
                bitmap
            }
        } catch (t: Throwable) {
            service = null
            lastError = describe(t)
            null
        }
    }

    private fun dropService() {
        val c = ctx()
        try {
            if (c != null) {
                Shizuku.unbindUserService(userServiceArgs(c), connection, true)
            }
        } catch (_: Throwable) {
        }
        service = null
    }

    private fun readAll(api: ISecureShot, total: Int): ByteArray? {
        val out = ByteArrayOutputStream(total)
        var offset = 0
        while (offset < total) {
            val want = minOf(CHUNK_BYTES, total - offset)
            val part = api.chunk(offset, want)
            if (part == null || part.isEmpty()) {
                lastError = "secure service stopped at $offset of $total"
                return null
            }
            out.write(part, 0, part.size)
            offset += part.size
        }
        return out.toByteArray()
    }

    private fun serviceOrBind(timeoutMs: Long): ISecureShot? {
        service?.let { return it }
        if (!isRunning()) {
            lastError = "Shizuku is not running"
            return null
        }
        if (!hasPermission()) {
            lastError = "Shizuku access is not granted — open ChessNow and Grant"
            return null
        }
        val c = ctx() ?: run {
            lastError = "no context"
            return null
        }
        val latch = CountDownLatch(1)
        connectLatch = latch
        try {
            Shizuku.bindUserService(userServiceArgs(c), connection)
        } catch (t: Throwable) {
            connectLatch = null
            lastError = "could not bind SecureShotService: " + describe(t)
            return null
        }
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            connectLatch = null
        }
        val api = service
        if (api == null && lastError.isBlank()) {
            lastError = "Shizuku did not connect in ${timeoutMs}ms — restart Shizuku, Grant again"
        }
        return api
    }

    private fun userServiceArgs(ctx: Context): Shizuku.UserServiceArgs =
        Shizuku.UserServiceArgs(
            ComponentName(ctx.packageName, SecureShotService::class.java.name)
        )
            .daemon(true)
            .processNameSuffix("shot")
            .debuggable(false)
            .version(4)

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
        return if (message.isNullOrBlank()) name else "$name: $message"
    }
}
