package com.chessnow.app

import android.os.Bundle
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.chessnow.app.databinding.ActivityPlayBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlayActivity : AppCompatActivity(), ChessBoardView.Listener {
    private lateinit var binding: ActivityPlayBinding
    private var playerWhite = true
    private var elo = 1200
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.boardView.listener = this
        binding.seekElo.max = 240
        binding.seekElo.progress = ((elo - 600) / 10)
        binding.tvElo.text = elo.toString()
        binding.seekElo.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                elo = 600 + p * 10
                binding.tvElo.text = elo.toString()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        binding.btnNew.setOnClickListener {
            playerWhite = true
            binding.boardView.resetStart()
            binding.tvStatus.text = "Your move (White)"
        }
        binding.btnNewBlack.setOnClickListener {
            playerWhite = false
            binding.boardView.resetStart()
            binding.tvStatus.text = "Engine thinking…"
            engineMove()
        }
        binding.btnBack.setOnClickListener { finish() }
    }

    override fun onPositionChanged(fen: String, lastSan: String?) {
        if (lastSan == null || busy) return
        val whiteToMove = fen.split(" ").getOrNull(1) != "b"
        val playersTurn = (playerWhite && whiteToMove) || (!playerWhite && !whiteToMove)
        if (playersTurn) binding.tvStatus.text = "Your move"
        else {
            binding.tvStatus.text = "Engine thinking…"
            engineMove()
        }
    }

    override fun onSelectionChanged() {}

    private fun engineMove() {
        if (busy) return
        busy = true
        val fen = binding.boardView.getFen()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                ChessEngine.analyze(fen, this@PlayActivity, elo)
            }
            val best = result.suggestions.firstOrNull()
            if (best != null) {
                try {
                    val board = ChessEngine.Board.fromFen(fen)
                    val move = board.generateLegalMoves().find { it.from == best.from && it.to == best.to }
                    if (move != null) {
                        board.makeMove(move)
                        binding.boardView.setFen(board.toFen())
                        binding.tvStatus.text = "Engine: ${best.san} — your move"
                    }
                } catch (_: Exception) {
                    binding.tvStatus.text = "Engine error"
                }
            } else {
                Toast.makeText(this@PlayActivity, "Game over", Toast.LENGTH_SHORT).show()
            }
            busy = false
        }
    }
}
