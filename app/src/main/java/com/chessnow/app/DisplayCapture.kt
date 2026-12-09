package com.chessnow.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Build
import java.lang.reflect.Method

/**
 * Display capture with FLAG_SECURE layers (runs inside Shizuku process).
 * Routes: ScreenCapture (API 31+), SurfaceControl (API 30+), screencap last.
 */
object DisplayCapture {

    enum class Route(val label: String) {
        NONE("no route"),
        SCREEN_CAPTURE("ScreenCapture.captureDisplay"),
        SURFACE_CONTROL("SurfaceControl.captureDisplay"),
        SCREENCAP("screencap")
    }

    @Volatile
    var route = Route.NONE
        private set

    @Volatile
    var lastError = ""
        private set

    fun capture(width: Int, height: Int): Bitmap? {
        val notes = ArrayList<String>(3)
        val size = if (width > 0 && height > 0) intArrayOf(width, height) else displaySize()
        val w = size[0]
        val h = size[1]
        if (w <= 0 || h <= 0) {
            lastError = "could not work out the screen size"
            return null
        }

        val routes = ArrayList<Pair<Route, () -> Bitmap>>(3)
        if (Build.VERSION.SDK_INT >= 31) {
            routes.add(Route.SCREEN_CAPTURE to { viaScreenCapture(w, h) })
        }
        if (Build.VERSION.SDK_INT >= 30) {
            routes.add(Route.SURFACE_CONTROL to { viaSurfaceControl(w, h) })
        }
        routes.add(Route.SCREENCAP to { viaScreencap() })

        var dark: Bitmap? = null
        for ((which, run) in routes) {
            val shot = attempt(which, notes, run) ?: continue
            if (looksBlack(shot)) {
                if (dark == null) dark = shot else shot.recycle()
                continue
            }
            dark?.recycle()
            lastError = ""
            return shot
        }
        lastError = notes.joinToString("; ").take(220)
        return dark
    }

    private inline fun attempt(which: Route, notes: MutableList<String>, block: () -> Bitmap): Bitmap? =
        try {
            block().also { route = which }
        } catch (t: Throwable) {
            notes.add(which.label + ": " + describe(t))
            null
        }

    private fun looksBlack(b: Bitmap): Boolean = try {
        val w = b.width
        val h = b.height
        if (w < 32 || h < 32) {
            false
        } else {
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
            n > 0 && dark * 100 / n >= 85
        }
    } catch (t: Throwable) {
        false
    }

    private fun viaScreenCapture(w: Int, h: Int): Bitmap {
        val scClass = Class.forName("android.window.ScreenCapture")
        val argsClass = Class.forName("android.window.ScreenCapture\$CaptureArgs")
        val listenerClass = Class.forName("android.window.ScreenCapture\$ScreenCaptureListener")
        val args = buildCaptureArgs(w, h)

        val methods = scClass.methods.filter {
            it.name == "captureDisplay" &&
                (it.parameterTypes.size == 2 || it.parameterTypes.size == 3)
        }
        val sync = Object()
        var buffer: Any? = null
        var err: Throwable? = null

        val listener = java.lang.reflect.Proxy.newProxyInstance(
            listenerClass.classLoader,
            arrayOf(listenerClass)
        ) { _, method, a ->
            if (method.name == "onScreenCaptureComplete" || method.name.contains("Complete")) {
                synchronized(sync) {
                    buffer = a?.getOrNull(0)
                    err = a?.getOrNull(1) as? Throwable
                    sync.notifyAll()
                }
            }
            null
        }

        val m = methods.firstOrNull { it.parameterTypes.size == 2 }
            ?: methods.firstOrNull { it.parameterTypes.size == 3 }
            ?: error("this build has no captureDisplay entry point")

        synchronized(sync) {
            if (m.parameterTypes.size == 2) {
                m.invoke(null, args, listener)
            } else {
                m.invoke(null, 0, args, listener)
            }
            sync.wait(4000)
        }
        if (err != null) throw err!!
        val buf = buffer ?: error("the system returned no frame")
        return toBitmap(buf)
    }

    private fun buildCaptureArgs(w: Int, h: Int): Any {
        val builderClass = Class.forName("android.window.ScreenCapture\$CaptureArgs\$Builder")
        val builder = builderClass.getDeclaredConstructor().newInstance()
        call(builder, "setSourceCrop", Rect(0, 0, w, h))
        call(builder, "setFrameScale", 1.0f)
        call(builder, "setCaptureSecureLayers", true)
        call(builder, "setAllowProtected", true)
        val build = builderClass.methods.first { it.name == "build" && it.parameterTypes.isEmpty() }
        return build.invoke(builder)
    }

    private fun viaSurfaceControl(w: Int, h: Int): Bitmap {
        val surfaceControl = Class.forName("android.view.SurfaceControl")
        val builderClass = Class.forName("android.view.SurfaceControl\$DisplayCaptureArgs\$Builder")

        val displayToken = displayToken()
        val builderCtor = builderClass.constructors.first {
            it.parameterTypes.size == 1 && it.parameterTypes[0].name.contains("IBinder")
        }
        val builder = builderCtor.newInstance(displayToken)
        call(builder, "setSourceCrop", Rect(0, 0, w, h))
        call(builder, "setSize", w, h)
        try { call(builder, "setSecureLayersVisible", true) } catch (_: Throwable) {}
        try { call(builder, "setCaptureSecureLayers", true) } catch (_: Throwable) {}

        val build = builderClass.methods.first { it.name == "build" && it.parameterTypes.isEmpty() }
        val args = build.invoke(builder)
        val captureDisplay = methodFor(surfaceControl, "captureDisplay", arrayOf(args))
            ?: error("this build has no SurfaceControl.captureDisplay")
        val buffer = captureDisplay.invoke(null, args) ?: error("the system returned no frame")
        return toBitmap(buffer)
    }

    private fun viaScreencap(): Bitmap {
        val p = Runtime.getRuntime().exec(arrayOf("screencap", "-p"))
        val bytes = p.inputStream.readBytes()
        p.waitFor()
        if (bytes.isEmpty()) error("screencap returned empty")
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: error("could not decode screencap")
    }

    private fun toBitmap(hardwareBufferish: Any): Bitmap {
        // ScreenshotHardwareBuffer or HardwareBuffer path via reflection
        try {
            val asBitmap = hardwareBufferish.javaClass.methods.firstOrNull {
                it.name == "asBitmap" && it.parameterTypes.isEmpty()
            }
            if (asBitmap != null) {
                return asBitmap.invoke(hardwareBufferish) as Bitmap
            }
        } catch (_: Throwable) {}

        try {
            val getBitmap = hardwareBufferish.javaClass.methods.firstOrNull {
                it.name == "getBitmap" && it.parameterTypes.isEmpty()
            }
            if (getBitmap != null) {
                return getBitmap.invoke(hardwareBufferish) as Bitmap
            }
        } catch (_: Throwable) {}

        // ScreenshotHardwareBuffer.unwrap / Bitmap.wrapHardwareBuffer
        try {
            val hb = hardwareBufferish.javaClass.methods.firstOrNull {
                it.name.contains("HardwareBuffer") && it.parameterTypes.isEmpty()
            }?.invoke(hardwareBufferish)
            if (hb != null) {
                val wrap = Bitmap::class.java.methods.firstOrNull {
                    it.name == "wrapHardwareBuffer" && it.parameterTypes.size >= 1
                }
                if (wrap != null) {
                    val bmp = wrap.invoke(null, hb, null) as? Bitmap
                    if (bmp != null) return bmp.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
        } catch (_: Throwable) {}

        error("could not convert capture buffer to Bitmap (" + hardwareBufferish.javaClass.name + ")")
    }

    private fun displayToken(): Any {
        val sc = Class.forName("android.view.SurfaceControl")
        for (name in listOf("getInternalDisplayToken", "getPhysicalDisplayToken")) {
            try {
                val m = sc.getDeclaredMethod(name)
                m.isAccessible = true
                val t = m.invoke(null)
                if (t != null) return t
            } catch (_: Throwable) {}
        }
        // Android 14+: SurfaceControl.getPhysicalDisplayToken(long)
        try {
            val ids = sc.getDeclaredMethod("getPhysicalDisplayIds").invoke(null) as LongArray
            val m = sc.getDeclaredMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
            return m.invoke(null, ids[0])!!
        } catch (t: Throwable) {
            error("no display token: " + describe(t))
        }
    }

    private fun displaySize(): IntArray {
        return try {
            val dm = android.content.res.Resources.getSystem().displayMetrics
            intArrayOf(dm.widthPixels, dm.heightPixels)
        } catch (_: Throwable) {
            intArrayOf(1080, 1920)
        }
    }

    private fun call(target: Any, name: String, vararg args: Any?): Any? {
        val types = args.map {
            when (it) {
                is Int -> Int::class.javaPrimitiveType
                is Float -> Float::class.javaPrimitiveType
                is Boolean -> Boolean::class.javaPrimitiveType
                is Long -> Long::class.javaPrimitiveType
                else -> it?.javaClass
            }
        }.toTypedArray()
        val m = target.javaClass.methods.firstOrNull {
            it.name == name && it.parameterTypes.size == types.size
        } ?: return null
        return m.invoke(target, *args)
    }

    private fun methodFor(cls: Class<*>, name: String, args: Array<Any?>): Method? {
        return cls.methods.firstOrNull {
            it.name == name && it.parameterTypes.size == args.size
        }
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
