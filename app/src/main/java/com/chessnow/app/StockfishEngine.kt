package com.chessnow.app

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Stockfish UCI — binary shipped in APK as jniLibs/.../libstockfish.so
 * Copied once to filesDir and executed (reliable chmod + path).
 */
object StockfishEngine {

    private const val TAG = "StockfishEngine"
    private const val LIB_NAME = "libstockfish.so"

    @Volatile private var process: Process? = null
    @Volatile private var writer: OutputStreamWriter? = null
    @Volatile private var reader: BufferedReader? = null
    @Volatile private var ready = false
    @Volatile private var lastErr: String? = null
    private val lock = ReentrantLock()

    data class SfResult(
        val bestUci: String,
        val evalCp: Int?,
        val mateIn: Int?,
        val multipv: List<PvLine>
    )

    data class PvLine(
        val rank: Int,
        val uci: String,
        val scoreCp: Int?,
        val mateIn: Int?
    )

    fun isReady(): Boolean = ready
    fun lastError(): String? = lastErr

    fun ensureStarted(context: Context): Boolean {
        lock.withLock {
            if (ready && process?.isAlive == true) return true
            return try {
                stopLocked()
                val bin = resolveBinary(context) ?: run {
                    lastErr = "Stockfish binary missing in APK"
                    return false
                }
                val pb = ProcessBuilder(bin.absolutePath).redirectErrorStream(true)
                val p = pb.start()
                process = p
                writer = OutputStreamWriter(p.outputStream)
                reader = BufferedReader(InputStreamReader(p.inputStream))

                sendLocked("uci")
                if (!waitForLocked("uciok", 5000)) {
                    stopLocked()
                    lastErr = "uciok timeout"
                    return false
                }
                sendLocked("setoption name MultiPV value 3")
                sendLocked("setoption name Threads value 2")
                sendLocked("setoption name Hash value 64")
                sendLocked("isready")
                if (!waitForLocked("readyok", 8000)) {
                    stopLocked()
                    lastErr = "readyok timeout"
                    return false
                }
                ready = true
                lastErr = null
                true
            } catch (e: Exception) {
                Log.e(TAG, "start failed", e)
                lastErr = e.message
                stopLocked()
                false
            }
        }
    }

    fun stop() {
        lock.withLock { stopLocked() }
    }

    private fun stopLocked() {
        ready = false
        try { sendLocked("quit") } catch (_: Exception) {}
        try { process?.destroy() } catch (_: Exception) {}
        try { process?.waitFor(300, TimeUnit.MILLISECONDS) } catch (_: Exception) {}
        try { process?.destroyForcibly() } catch (_: Exception) {}
        process = null
        writer = null
        reader = null
    }

    fun analyze(
        context: Context,
        fen: String,
        eloTarget: Int?,
        moveTimeMs: Int = 500
    ): SfResult? {
        if (!ensureStarted(context)) return null
        return lock.withLock {
            try {
                if (eloTarget == null) {
                    sendLocked("setoption name UCI_LimitStrength value false")
                    sendLocked("setoption name Skill Level value 20")
                } else {
                    val elo = eloTarget.coerceIn(600, 3190)
                    if (elo < 1320) {
                        val skill = ((elo - 600) * 9 / 719).coerceIn(0, 9)
                        sendLocked("setoption name UCI_LimitStrength value false")
                        sendLocked("setoption name Skill Level value $skill")
                    } else {
                        sendLocked("setoption name Skill Level value 20")
                        sendLocked("setoption name UCI_LimitStrength value true")
                        sendLocked("setoption name UCI_Elo value $elo")
                    }
                }
                sendLocked("setoption name MultiPV value 3")
                sendLocked("ucinewgame")
                sendLocked("isready")
                waitForLocked("readyok", 2500)

                sendLocked("position fen $fen")
                sendLocked("go movetime $moveTimeMs")

                val lines = mutableListOf<PvLine>()
                var best: String? = null
                val deadline = System.currentTimeMillis() + moveTimeMs + 3500
                val r = reader ?: return null

                while (System.currentTimeMillis() < deadline) {
                    val line = r.readLine() ?: break
                    when {
                        line.startsWith("info ") && line.contains(" multipv ") -> {
                            parseInfoLine(line)?.let { pv ->
                                val existing = lines.indexOfFirst { it.rank == pv.rank }
                                if (existing >= 0) lines[existing] = pv else lines.add(pv)
                            }
                        }
                        line.startsWith("bestmove ") -> {
                            best = line.split(" ").getOrNull(1)
                            break
                        }
                    }
                }

                if (best == null || best == "(none)" || best == "0000") {
                    sendLocked("stop")
                    return null
                }

                lines.sortBy { it.rank }
                val top = lines.firstOrNull()
                SfResult(
                    bestUci = best,
                    evalCp = top?.scoreCp,
                    mateIn = top?.mateIn,
                    multipv = lines
                )
            } catch (e: Exception) {
                Log.e(TAG, "analyze failed", e)
                ready = false
                null
            }
        }
    }

    private fun parseInfoLine(line: String): PvLine? {
        val parts = line.split(" ")
        fun after(key: String): String? {
            val i = parts.indexOf(key)
            return if (i >= 0 && i + 1 < parts.size) parts[i + 1] else null
        }
        val mpv = after("multipv")?.toIntOrNull() ?: return null
        val scoreType = after("score") ?: return null
        var cp: Int? = null
        var mate: Int? = null
        when (scoreType) {
            "cp" -> cp = after("cp")?.toIntOrNull()
            "mate" -> mate = after("mate")?.toIntOrNull()
        }
        val pvIdx = parts.indexOf("pv")
        if (pvIdx < 0 || pvIdx + 1 >= parts.size) return null
        val firstMove = parts[pvIdx + 1]
        if (firstMove.length < 4) return null
        return PvLine(mpv, firstMove, cp, mate)
    }

    private fun sendLocked(cmd: String) {
        val w = writer ?: return
        w.write(cmd)
        w.write("\n")
        w.flush()
    }

    private fun waitForLocked(token: String, timeoutMs: Long): Boolean {
        val r = reader ?: return false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val line = r.readLine() ?: return false
            if (line.contains(token)) return true
        }
        return false
    }

    private fun resolveBinary(context: Context): File? {
        val dest = File(context.filesDir, "stockfish")
        if (dest.exists() && dest.canExecute() && dest.length() > 1_000_000L) {
            return dest
        }

        val candidates = mutableListOf<File>()
        context.applicationInfo.nativeLibraryDir?.let { dir ->
            candidates += File(dir, LIB_NAME)
            candidates += File(dir, "stockfish")
        }
        try {
            val libRoot = File(context.applicationInfo.nativeLibraryDir).parentFile
            libRoot?.listFiles()?.forEach { abiDir ->
                candidates += File(abiDir, LIB_NAME)
            }
        } catch (_: Exception) {}

        val src = candidates.firstOrNull { it.exists() && it.length() > 1_000_000L }
            ?: return null

        return try {
            FileInputStream(src).use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output) }
            }
            dest.setReadable(true)
            dest.setExecutable(true)
            try {
                Runtime.getRuntime().exec(arrayOf("chmod", "755", dest.absolutePath)).waitFor()
            } catch (_: Exception) {}
            if (dest.exists() && dest.length() > 1_000_000L) dest else null
        } catch (e: Exception) {
            Log.e(TAG, "copy binary failed", e)
            if (src.canExecute()) src else null
        }
    }
}
