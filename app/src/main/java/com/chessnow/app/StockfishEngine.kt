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
 * Stockfish via UCI subprocess.
 * Binary from assets/engines/ (installed by CI) or already extracted filesDir.
 */
object StockfishEngine {

    private const val TAG = "StockfishEngine"
    private const val ASSET_NAME = "engines/stockfish"

    @Volatile private var process: Process? = null
    @Volatile private var writer: OutputStreamWriter? = null
    @Volatile private var reader: BufferedReader? = null
    @Volatile private var ready = false
    @Volatile private var binaryPath: String? = null
    private val lock = ReentrantLock()

    data class SfResult(
        val bestUci: String,
        val evalCp: Int?,          // centipawns from side to move, or null if mate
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

    fun ensureStarted(context: Context): Boolean {
        lock.withLock {
            if (ready && process?.isAlive == true) return true
            return try {
                stopLocked()
                val bin = extractBinary(context) ?: return false
                binaryPath = bin.absolutePath
                val pb = ProcessBuilder(bin.absolutePath)
                    .redirectErrorStream(true)
                val p = pb.start()
                process = p
                writer = OutputStreamWriter(p.outputStream)
                reader = BufferedReader(InputStreamReader(p.inputStream))

                sendLocked("uci")
                if (!waitForLocked("uciok", 3000)) {
                    stopLocked()
                    return false
                }
                // Default: MultiPV 3 for alternatives
                sendLocked("setoption name MultiPV value 3")
                sendLocked("setoption name Threads value 2")
                sendLocked("setoption name Hash value 64")
                sendLocked("isready")
                if (!waitForLocked("readyok", 5000)) {
                    stopLocked()
                    return false
                }
                ready = true
                true
            } catch (e: Exception) {
                Log.e(TAG, "start failed", e)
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

    /**
     * @param eloTarget null = full strength; else UCI_Elo (1320..3190 typical)
     * @param moveTimeMs thinking time
     */
    fun analyze(
        context: Context,
        fen: String,
        eloTarget: Int?,
        moveTimeMs: Int = 500
    ): SfResult? {
        if (!ensureStarted(context)) return null
        return lock.withLock {
            try {
                // Strength
                if (eloTarget == null) {
                    sendLocked("setoption name UCI_LimitStrength value false")
                } else {
                    val elo = eloTarget.coerceIn(1320, 3190)
                    sendLocked("setoption name UCI_LimitStrength value true")
                    sendLocked("setoption name UCI_Elo value $elo")
                }
                sendLocked("setoption name MultiPV value 3")
                sendLocked("ucinewgame")
                sendLocked("isready")
                waitForLocked("readyok", 2000)

                sendLocked("position fen $fen")
                sendLocked("go movetime $moveTimeMs")

                val lines = mutableListOf<PvLine>()
                var best: String? = null
                val deadline = System.currentTimeMillis() + moveTimeMs + 2500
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
                    // emergency stop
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
        // info depth 12 multipv 1 score cp 34 nodes ... pv e2e4 e7e5 ...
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

    private fun extractBinary(context: Context): File? {
        val out = File(context.filesDir, "stockfish")
        if (out.exists() && out.canExecute() && out.length() > 1_000_000) {
            return out
        }
        return try {
            context.assets.open(ASSET_NAME).use { input ->
                FileOutputStream(out).use { output ->
                    input.copyTo(output)
                }
            }
            out.setReadable(true, true)
            out.setExecutable(true, true)
            // Also try chmod via shell for some devices
            try {
                Runtime.getRuntime().exec(arrayOf("chmod", "755", out.absolutePath)).waitFor()
            } catch (_: Exception) {}
            if (out.exists() && out.length() > 1_000_000) out else null
        } catch (e: Exception) {
            Log.e(TAG, "extract failed — put binary in assets/$ASSET_NAME", e)
            null
        }
    }
}
