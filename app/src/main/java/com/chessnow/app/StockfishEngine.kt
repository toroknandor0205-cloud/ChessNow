package com.chessnow.app

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Embedded Stockfish (libstockfish.so) via UCI.
 */
object StockfishEngine {

    private const val TAG = "StockfishEngine"

    private val lock = ReentrantLock()
    private var process: Process? = null
    private var writer: OutputStreamWriter? = null
    private var reader: BufferedReader? = null
    @Volatile private var ready = false
    @Volatile private var lastErr: String? = null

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
                // Strength control: Skill Level covers beginners; UCI_Elo for mid+.
                // Always re-apply before every search so the SeekBar is respected.
                val goCmd: String
                if (eloTarget == null) {
                    sendLocked("setoption name UCI_LimitStrength value false")
                    sendLocked("setoption name Skill Level value 20")
                    goCmd = "go movetime ${moveTimeMs.coerceAtLeast(400)}"
                } else {
                    val elo = eloTarget.coerceIn(600, 3190)
                    when {
                        elo <= 800 -> {
                            sendLocked("setoption name UCI_LimitStrength value false")
                            sendLocked("setoption name Skill Level value 0")
                            goCmd = "go depth 3"
                        }
                        elo <= 1100 -> {
                            val skill = 1 + ((elo - 800) * 2 / 300)
                            sendLocked("setoption name UCI_LimitStrength value false")
                            sendLocked("setoption name Skill Level value ${skill.coerceIn(1, 3)}")
                            goCmd = "go depth 5"
                        }
                        elo < 1320 -> {
                            val skill = 4 + ((elo - 1100) * 5 / 219)
                            sendLocked("setoption name UCI_LimitStrength value false")
                            sendLocked("setoption name Skill Level value ${skill.coerceIn(4, 9)}")
                            goCmd = "go depth 7"
                        }
                        else -> {
                            sendLocked("setoption name Skill Level value 20")
                            sendLocked("setoption name UCI_LimitStrength value true")
                            sendLocked("setoption name UCI_Elo value $elo")
                            val mt = when {
                                elo >= 2600 -> moveTimeMs.coerceAtLeast(600)
                                elo >= 2000 -> moveTimeMs.coerceAtLeast(450)
                                else -> moveTimeMs.coerceAtLeast(350)
                            }
                            goCmd = "go movetime $mt"
                        }
                    }
                }
                sendLocked("setoption name MultiPV value 3")
                sendLocked("isready")
                waitForLocked("readyok", 2500)

                sendLocked("position fen $fen")
                sendLocked(goCmd)

                val lines = mutableListOf<PvLine>()
                var best: String? = null
                val deadline = System.currentTimeMillis() + 12_000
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
        var multipv = 1
        var scoreCp: Int? = null
        var mateIn: Int? = null
        var pvUci: String? = null
        var i = 0
        while (i < parts.size) {
            when (parts[i]) {
                "multipv" -> { multipv = parts.getOrNull(i + 1)?.toIntOrNull() ?: 1; i += 2 }
                "score" -> {
                    val kind = parts.getOrNull(i + 1)
                    val value = parts.getOrNull(i + 2)?.toIntOrNull()
                    when (kind) {
                        "cp" -> scoreCp = value
                        "mate" -> mateIn = value
                    }
                    i += 3
                }
                "pv" -> {
                    pvUci = parts.getOrNull(i + 1)
                    break
                }
                else -> i++
            }
        }
        val uci = pvUci ?: return null
        return PvLine(multipv, uci, scoreCp, mateIn)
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
        val native = File(context.applicationInfo.nativeLibraryDir, "libstockfish.so")
        if (native.exists() && native.canExecute()) return native

        val out = File(context.filesDir, "stockfish")
        if (out.exists() && out.length() > 1_000_000 && out.canExecute()) return out

        return try {
            context.assets.open("stockfish").use { input ->
                FileOutputStream(out).use { output -> input.copyTo(output) }
            }
            out.setExecutable(true)
            if (out.exists()) out else null
        } catch (_: Exception) {
            if (native.exists()) native else null
        }
    }
}
