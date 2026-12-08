package com.chessnow.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.chessnow.app.databinding.ActivityMainBinding
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val SHIZUKU_REQ = 1001

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(this, "Notification permission recommended", Toast.LENGTH_SHORT).show()
        }
    }

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode != SHIZUKU_REQ) return@OnRequestPermissionResultListener
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Shizuku OK — rated games enabled", Toast.LENGTH_LONG).show()
                updateShizukuStatus()
            } else {
                Toast.makeText(this, "Shizuku permission denied", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        requestNotificationPermissionIfNeeded()
        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Exception) {}

        binding.btnPermission.setOnClickListener {
            requestOverlayPermission()
        }

        binding.btnShizuku.setOnClickListener {
            grantShizuku()
        }

        binding.btnOpenShizuku.setOnClickListener {
            openShizukuApp()
        }

        binding.btnStart.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Először engedélyezd az overlay-t", Toast.LENGTH_LONG).show()
                requestOverlayPermission()
                return@setOnClickListener
            }
            startOverlayService()
        }

        binding.btnStop.setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
            Toast.makeText(this, "Overlay stopped", Toast.LENGTH_SHORT).show()
        }

        updateShizukuStatus()
    }

    override fun onResume() {
        super.onResume()
        updateShizukuStatus()
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun updateShizukuStatus() {
        val status = try {
            when {
                !Shizuku.pingBinder() -> "Shizuku: NINCS FUTVA — indítsd a Shizuku appot"
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED ->
                    "Shizuku: fut, de nincs engedély — nyomd a Grant Shizuku gombot"
                else -> "Shizuku: OK — rated meccsekhez kész"
            }
        } catch (_: Exception) {
            "Shizuku: nincs telepítve"
        }
        binding.tvShizukuStatus.text = status
    }

    private fun grantShizuku() {
        try {
            if (!Shizuku.pingBinder()) {
                Toast.makeText(this, "Először indítsd a Shizuku appot (Wireless debugging)", Toast.LENGTH_LONG).show()
                openShizukuApp()
                return
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Shizuku már OK", Toast.LENGTH_SHORT).show()
                updateShizukuStatus()
                return
            }
            Shizuku.requestPermission(SHIZUKU_REQ)
        } catch (e: Exception) {
            Toast.makeText(this, "Shizuku hiba: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openShizukuApp() {
        try {
            val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
            if (launch != null) {
                startActivity(launch)
            } else {
                // Open Play Store / download page
                startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://shizuku.rikka.app/download/")
                    )
                )
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Shizuku app not found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun requestOverlayPermission() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            Toast.makeText(this, "Kapcsold BE a ChessNow engedélyt a listában", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "Overlay permission already granted", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startOverlayService() {
        val intent = Intent(this, OverlayService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            val msg = if (ShizukuCapture.isAvailable()) {
                "Overlay + Shizuku OK — rated games enabled"
            } else {
                "Overlay started — for rated games set up Shizuku"
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Failed to start: ${e.message}", Toast.LENGTH_LONG).show()
            e.printStackTrace()
        }
    }
}
