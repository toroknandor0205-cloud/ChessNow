package com.chessnow.app

import android.os.Handler
import android.os.Looper

/** Simple dual chess clock. White index 0, Black index 1. */
class GameClock(
    private var whiteMs: Long,
    private var blackMs: Long,
    private val incrementMs: Long,
    private val onTick: (whiteMs: Long, blackMs: Long, activeWhite: Boolean) -> Unit,
    private val onFlag: (whiteFlagged: Boolean) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var activeWhite = true
    private var lastTick = 0L

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            val dt = now - lastTick
            lastTick = now
            if (activeWhite) {
                whiteMs = (whiteMs - dt).coerceAtLeast(0L)
                if (whiteMs == 0L) {
                    stop()
                    onFlag(true)
                    onTick(whiteMs, blackMs, activeWhite)
                    return
                }
            } else {
                blackMs = (blackMs - dt).coerceAtLeast(0L)
                if (blackMs == 0L) {
                    stop()
                    onFlag(false)
                    onTick(whiteMs, blackMs, activeWhite)
                    return
                }
            }
            onTick(whiteMs, blackMs, activeWhite)
            handler.postDelayed(this, 100L)
        }
    }

    fun start(whiteToMove: Boolean) {
        if (whiteMs <= 0L && blackMs <= 0L) return
        activeWhite = whiteToMove
        if (running) return
        running = true
        lastTick = System.currentTimeMillis()
        handler.post(ticker)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(ticker)
    }

    /** Call after a legal move by the side that just moved. */
    fun onMovePlayed(wasWhite: Boolean) {
        if (incrementMs > 0L) {
            if (wasWhite) whiteMs += incrementMs else blackMs += incrementMs
        }
        activeWhite = !wasWhite
        lastTick = System.currentTimeMillis()
        onTick(whiteMs, blackMs, activeWhite)
        if (!running && whiteMs > 0L && blackMs > 0L) {
            start(activeWhite)
        }
    }

    fun reset(whiteMs: Long, blackMs: Long) {
        stop()
        this.whiteMs = whiteMs
        this.blackMs = blackMs
        activeWhite = true
        onTick(this.whiteMs, this.blackMs, activeWhite)
    }

    fun whiteRemaining(): Long = whiteMs
    fun blackRemaining(): Long = blackMs
    fun isRunning(): Boolean = running

    companion object {
        fun format(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val m = totalSec / 60L
            val s = totalSec % 60L
            return "%d:%02d".format(m, s)
        }
    }
}
