package com.chessnow.app

import android.graphics.Bitmap
import android.graphics.Rect

/**
 * Chess Reviewer–style vision:
 * Learn templates from START → every frame classify all 64 squares → FEN.
 */
object BoardVision {

    data class BoardRegion(val bounds: Rect, val flipped: Boolean = false)

    data class VisionResult(
        val fen: String,
        val board: BoardRegion,
        val confidence: Float
    )

    private var templates: Templates? = null
    private var whiteAtBottom = true
    private var boardLeft = 0
    private var boardTop = 0
    private var boardSize = 0
    private val tracker = Tracker()

    private var stableKey: String? = null
    private var stablePos: CharArray? = null
    private var pendingKey: String? = null
    private var pendingCount = 0

    var lastError: String = ""
        private set

    fun isLearned(): Boolean = templates != null
    fun currentPosition(): String = tracker.fen(stablePos ?: CharArray(64) { '.' })

    fun resetLearn() {
        templates = null
        tracker.reset()
        stableKey = null
        stablePos = null
        pendingKey = null
        pendingCount = 0
        boardSize = 0
        lastError = ""
    }

    fun learnFromStart(bitmap: Bitmap, flipped: Boolean): Boolean {
        val found = findBoardOn(bitmap)
        if (found == null) {
            lastError = "Board not found. Show the full board and try again."
            return false
        }
        boardLeft = found.left
        boardTop = found.top
        boardSize = found.size
        val px = cropBoard(bitmap, found) ?: run {
            lastError = "Could not crop the board."
            return false
        }
        val small = Vision.downscale(px, found.size)
        val res = Vision.learn(small)
        if (res.templates == null) {
            lastError = res.error ?: "Learn failed. Use START position, no highlights."
            return false
        }
        templates = res.templates
        whiteAtBottom = if (flipped) !res.whiteBottom else res.whiteBottom
        tracker.reset()
        stableKey = Chess.START
        stablePos = startPos()
        pendingKey = null
        pendingCount = 0
        lastError = ""
        return true
    }

    fun analyzeScreenshot(bitmap: Bitmap, preferFlipped: Boolean = false): VisionResult? {
        val tpl = templates
        if (tpl == null) {
            lastError = "Learn first on START position"
            return null
        }

        var found: BoardFinder.Found? = null
        if (boardSize > 0) {
            val s = boardSize
            if (boardLeft >= 0 && boardTop >= 0 &&
                boardLeft + s <= bitmap.width && boardTop + s <= bitmap.height
            ) {
                val all = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(all, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val sc = BoardFinder.score(all, bitmap.width, bitmap.height, boardLeft, boardTop, s, 4, 0.12f)
                if (sc >= 0.5f) {
                    found = BoardFinder.Found(boardLeft, boardTop, s, sc)
                }
            }
        }
        if (found == null) {
            found = findBoardOn(bitmap)
            if (found != null) {
                boardLeft = found.left
                boardTop = found.top
                boardSize = found.size
            }
        }
        if (found == null) {
            lastError = Vision.lastProblem.ifBlank { "Looking for board…" }
            return null
        }

        val px = cropBoard(bitmap, found) ?: return null
        val small = Vision.downscale(px, found.size)
        val obs = Vision.readPosition(small, tpl, whiteAtBottom)
        if (obs == null) {
            lastError = Vision.lastProblem.ifBlank { "Position misread" }
            val pos = stablePos
            if (pos != null) {
                val fen = tracker.fen(pos)
                return VisionResult(
                    fen,
                    BoardRegion(Rect(found.left, found.top, found.left + found.size, found.top + found.size), !whiteAtBottom),
                    0.4f
                )
            }
            return null
        }

        val key = Chess.placement(obs)
        if (key == stableKey) {
            pendingKey = null
            pendingCount = 0
        } else if (key == pendingKey) {
            pendingCount++
            if (pendingCount >= 2) {
                stableKey = key
                stablePos = obs
                pendingKey = null
                pendingCount = 0
                tracker.update(obs, whiteAtBottom)
            }
        } else {
            pendingKey = key
            pendingCount = 1
        }

        val pos = stablePos ?: obs
        if (stablePos == null) {
            stablePos = obs
            stableKey = key
            tracker.update(obs, whiteAtBottom)
        }

        val fen = tracker.fen(pos)
        lastError = ""
        return VisionResult(
            fen,
            BoardRegion(Rect(found.left, found.top, found.left + found.size, found.top + found.size), !whiteAtBottom),
            if (key == stableKey) 0.95f else 0.7f
        )
    }

    private fun startPos(): CharArray {
        val p = CharArray(64) { '.' }
        val back = "rnbqkbnr"
        val BACK = "RNBQKBNR"
        for (f in 0..7) {
            p[f] = BACK[f]
            p[8 + f] = 'P'
            p[48 + f] = 'p'
            p[56 + f] = back[f]
        }
        return p
    }

    private fun findBoardOn(bitmap: Bitmap): BoardFinder.Found? {
        val w = bitmap.width
        val h = bitmap.height
        val all = IntArray(w * h)
        bitmap.getPixels(all, 0, w, 0, 0, w, h)
        return BoardFinder.find(all, w, h)
    }

    private fun cropBoard(bitmap: Bitmap, f: BoardFinder.Found): IntArray? {
        val s = f.size
        if (s < Vision.B / 2) return null
        if (f.left < 0 || f.top < 0 || f.left + s > bitmap.width || f.top + s > bitmap.height) return null
        val px = IntArray(s * s)
        bitmap.getPixels(px, 0, s, f.left, f.top, s, s)
        return px
    }

    fun squareToScreen(board: Rect, square: Int, flipped: Boolean): Pair<Float, Float> {
        val file = square % 8
        val rank = square / 8
        val screenFile = if (flipped) 7 - file else file
        val screenRank = if (flipped) rank else 7 - rank
        val cx = board.left + (screenFile + 0.5f) * board.width() / 8f
        val cy = board.top + (screenRank + 0.5f) * board.height() / 8f
        return cx to cy
    }
}
