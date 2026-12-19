package com.chessnow.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.chessnow.app.databinding.ActivityToolsBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Settings screen (nav label: Settings). Class kept as ToolsActivity for manifest stability. */
class ToolsActivity : AppCompatActivity(), ChessBoardView.Listener {

    private lateinit var binding: ActivityToolsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityToolsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        overridePendingTransition(R.anim.fade_slide_in, R.anim.fade_out)

        binding.boardView.listener = this
        binding.boardView.applyTheme(AppPrefs.boardTheme(this))
        binding.boardView.setShowCoordinates(AppPrefs.showCoordinates(this))

        binding.btnBack.setOnClickListener {
            finish()
            overridePendingTransition(R.anim.fade_in, R.anim.fade_slide_out)
        }

        binding.switchSound.isChecked = AppPrefs.soundEnabled(this)
        binding.switchHaptic.isChecked = AppPrefs.hapticEnabled(this)
        binding.switchCoords.isChecked = AppPrefs.showCoordinates(this)
        binding.switchAutoFlip.isChecked = AppPrefs.autoFlip(this)

        binding.switchSound.setOnCheckedChangeListener { _, on ->
            AppPrefs.setSoundEnabled(this, on)
            if (on) SoundHelper.playMove(this)
        }
        binding.switchHaptic.setOnCheckedChangeListener { _, on ->
            AppPrefs.setHapticEnabled(this, on)
            if (on) SoundHelper.playMove(this)
        }
        binding.switchCoords.setOnCheckedChangeListener { _, on ->
            AppPrefs.setShowCoordinates(this, on)
            binding.boardView.setShowCoordinates(on)
        }
        binding.switchAutoFlip.setOnCheckedChangeListener { _, on ->
            AppPrefs.setAutoFlip(this, on)
        }

        binding.btnTheme.setOnClickListener { pickTheme() }
        binding.btnSoundPack.setOnClickListener { pickSoundPack() }
        binding.btnHistory.setOnClickListener { showHistory() }

        binding.btnOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } else {
                startService(Intent(this, OverlayService::class.java))
                Toast.makeText(this, "Overlay started", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnStopOverlay.setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
            Toast.makeText(this, "Overlay stopped", Toast.LENGTH_SHORT).show()
        }

        refreshLabels()
    }

    private fun refreshLabels() {
        binding.tvThemeValue.text = AppPrefs.boardTheme(this).label
        binding.tvSoundPack.text = "Pack: ${AppPrefs.soundPack(this).label}"
        val n = GameHistory.list(this).size
        binding.tvHistoryCount.text = "$n saved game${if (n == 1) "" else "s"}"
    }

    private fun pickTheme() {
        val themes = AppPrefs.BoardTheme.values()
        AlertDialog.Builder(this)
            .setTitle("Board theme")
            .setItems(themes.map { it.label }.toTypedArray()) { _, which ->
                val t = themes[which]
                AppPrefs.setBoardTheme(this, t)
                binding.boardView.applyTheme(t)
                refreshLabels()
                SoundHelper.playMove(this)
            }
            .show()
    }

    private fun pickSoundPack() {
        val packs = AppPrefs.SoundPack.values()
        AlertDialog.Builder(this)
            .setTitle("Sound pack")
            .setItems(packs.map { it.label }.toTypedArray()) { _, which ->
                val p = packs[which]
                AppPrefs.setSoundPack(this, p)
                AppPrefs.setSoundEnabled(this, p != AppPrefs.SoundPack.SILENT)
                binding.switchSound.isChecked = AppPrefs.soundEnabled(this)
                refreshLabels()
                if (p != AppPrefs.SoundPack.SILENT) SoundHelper.previewPack(this, p)
            }
            .show()
    }

    private fun showHistory() {
        val games = GameHistory.list(this)
        if (games.isEmpty()) {
            Toast.makeText(this, "No saved games yet", Toast.LENGTH_SHORT).show()
            return
        }
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)
        val labels = games.map { "${fmt.format(Date(it.timestamp))} · ${it.title} · ${it.result}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Game history")
            .setItems(labels) { _, which ->
                val g = games[which]
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("pgn", g.pgn))
                Toast.makeText(this, "PGN copied: ${g.title}", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Clear all") { _, _ ->
                games.forEach { GameHistory.delete(this, it.id) }
                refreshLabels()
            }
            .show()
    }

    override fun onPositionChanged(fen: String, lastSan: String?) {}
    override fun onSelectionChanged() {}
}
