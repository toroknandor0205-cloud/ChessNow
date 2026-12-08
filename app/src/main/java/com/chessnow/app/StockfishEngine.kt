package com.chessnow.app

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.GZIPInputStream
import kotlin.concurrent.withLock

/**
 * Stockfish via UCI. Binary downloaded once to filesDir (not shipped in APK).
 */
object StockfishEngine {

    private const val TAG = "StockfishEngine"

    // Official SF 19 android builds
    private const val URL_ARM64 =
        "https://github.com/official-stockfish/Stockfish/releases/download/sf_19/stockfish-android-arm64-universal.tar.gz"
    private const val URL_ARMV7 =
        "https://github.com/official-stockfish/Stockfish/releases/download/sf_19/stockfish-android-armv7-neon.tar.gz"

    @Volatile private var process: Process? = null
    @Volatile private var writer: OutputStreamWriter? = null
    @Volatile private var reader: BufferedReader? = null
    @Volatile private var ready = false
    @Volatile private var downloadError: String? = null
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
    fun lastError(): String? = downloadError

    fun ensureStarted(context: Context): Boolean {
        lock.withLock {
            if (ready && process?.isAlive == true) return true
            return try {
                stopLocked()
                val bin = ensureBinary(context) ?: return false
                val pb = ProcessBuilder(bin.absolutePath).redirectErrorStream(true)
                val p = pb.start()
                process = p
                writer = OutputStreamWriter(p.outputStream)
                reader = BufferedReader(InputStreamReader(p.inputStream))

                sendLocked("uci")
                if (!waitForLocked("uciok", 4000)) {
                    stopLocked()
                    downloadError = "Stockfish uciok timeout"
                    return false
                }
                sendLocked("setoption name MultiPV value 3")
                sendLocked("setoption name Threads value 2")
                sendLocked("setoption name Hash value 64")
                sendLocked("isready")
                if (!waitForLocked("readyok", 6000)) {
                    stopLocked()
                    downloadError = "Stockfish readyok timeout"
                    return false
                }
                ready = true
                downloadError = null
                true
            } catch (e: Exception) {
                Log.e(TAG, "start failed", e)
                downloadError = e.message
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
                val deadline = System.currentTimeMillis() + moveTimeMs + 3000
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

    private fun ensureBinary(context: Context): File? {
        val out = File(context.filesDir, "stockfish")
        if (out.exists() && out.canExecute() && out.length() > 1_000_000L) {
            return out
        }
        return try {
            downloadAndExtract(context, out)
            if (out.exists() && out.length() > 1_000_000L) {
                out.setReadable(true)
                out.setExecutable(true)
                try {
                    Runtime.getRuntime().exec(arrayOf("chmod", "755", out.absolutePath)).waitFor()
                } catch (_: Exception) {}
                out
            } else {
                downloadError = "Stockfish download incomplete"
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "download failed", e)
            downloadError = e.message
            null
        }
    }

    private fun preferredUrl(): String {
        val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
        return when {
            abis.any { it.contains("arm64") } -> URL_ARM64
            abis.any { it.contains("armeabi") || it.contains("armv7") } -> URL_ARMV7
            else -> URL_ARM64
        }
    }

    private fun downloadAndExtract(context: Context, outBin: File) {
        val url = preferredUrl()
        downloadError = "Downloading Stockfish…"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30000
            readTimeout = 120000
            instanceFollowRedirects = true
            requestMethod = "GET"
        }
        conn.connect()
        if (conn.responseCode !in 200..299) {
            throw IllegalStateException("HTTP ${conn.responseCode} downloading Stockfish")
        }

        // tar.gz — stream gunzip, find binary entry, write to outBin
        val tmpTar = File(context.cacheDir, "sf.tar")
        try {
            conn.inputStream.use { raw ->
                GZIPInputStream(raw).use { gz ->
                    FileOutputStream(tmpTar).use { fos -> gz.copyTo(fos) }
                }
            }
            // Minimal tar extract: find large file entry named stockfish*
            extractStockfishFromTar(tmpTar, outBin)
        } finally {
            tmpTar.delete()
            try { conn.disconnect() } catch (_: Exception) {}
        }
    }

    /** Very small ustar reader — enough for Stockfish release tarball. */
    private fun extractStockfishFromTar(tarFile: File, outBin: File) {
        tarFile.inputStream().buffered().use { input ->
            val header = ByteArray(512)
            while (true) {
                var read = 0
                while (read < 512) {
                    val n = input.read(header, read, 512 - read)
                    if (n < 0) return
                    read += n
                }
                if (header.all { it == 0.toByte() }) return

                val name = header.copyOfRange(0, 100).toString(Charsets.US_ASCII).trim { it <= ' ' || it == 0.toChar() }
                val sizeOctal = header.copyOfRange(124, 136).toString(Charsets.US_ASCII).trim { it <= ' ' || it == 0.toChar() }
                val size = sizeOctal.toLongOrNull(8) ?: 0L
                val typeFlag = header[156].toInt().toChar()

                val isBinary = typeFlag == '0' || typeFlag == 0.toChar() || typeFlag == ' '
                val nameOk = name.endsWith("stockfish-android-arm64-universal") ||
                    name.endsWith("stockfish-android-armv7-neon") ||
                    (name.contains("stockfish") && !name.contains(".") && size > 1_000_000L)

                if (isBinary && nameOk && size > 1_000_000L) {
                    FileOutputStream(outBin).use { fos ->
                        var remaining = size
                        val buf = ByteArray(64 * 1024)
                        while (remaining > 0) {
                            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                            if (n <= 0) break
                            fos.write(buf, 0, n)
                            remaining -= n
                        }
                    }
                    // skip pad to 512
                    val pad = ((512 - (size % 512)) % 512).toInt()
                    if (pad > 0) input.skip(pad.toLong())
                    return
                } else {
                    // skip file data + padding
                    var remaining = size
                    while (remaining > 0) {
                        val skipped = input.skip(remaining)
                        if (skipped <= 0) {
                            // force read
                            if (input.read() < 0) return
                            remaining--
                        } else remaining -= skipped
                    }
                    val pad = ((512 - (size % 512)) % 512).toInt()
                    if (pad > 0) input.skip(pad.toLong())
                }
            }
        }
    }
}
