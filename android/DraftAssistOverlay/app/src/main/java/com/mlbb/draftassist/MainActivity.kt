package com.mlbb.draftassist

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val apiBaseUrl = findViewById<EditText>(R.id.apiBaseUrl)
        val apiStatus = findViewById<TextView>(R.id.apiStatus)
        apiBaseUrl.setText(Prefs.getApiBase(this))
        findViewById<Button>(R.id.btnStart).setOnClickListener {
            val base = validApiBase(apiBaseUrl) ?: return@setOnClickListener
            Prefs.setApiBase(this, base)
            ensureOverlayPermissionAndStart()
        }
        findViewById<Button>(R.id.btnTestApi).setOnClickListener { button ->
            val base = validApiBase(apiBaseUrl) ?: return@setOnClickListener
            button.isEnabled = false
            thread {
                val result = try {
                    ApiClient.health(base)
                } catch (ex: Exception) {
                    "API connection failed: ${ex.message}"
                }
                runOnUiThread {
                    button.isEnabled = true
                    apiStatus.text = result
                }
            }
        }
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
        }
        findViewById<Button>(R.id.btnCredits).setOnClickListener {
            startActivity(Intent(this, CreditsActivity::class.java))
        }
    }

    private fun validApiBase(field: EditText): String? {
        val base = field.text?.toString()?.trim()?.trimEnd('/').orEmpty()
        val uri = Uri.parse(base)
        if (uri.scheme !in listOf("http", "https") || uri.host.isNullOrBlank()) {
            field.error = "Enter a full URL, such as http://192.168.1.23:8000"
            return null
        }
        return base
    }

    private fun ensureOverlayPermissionAndStart() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            Toast.makeText(this, "Grant overlay permission, then tap Start again", Toast.LENGTH_LONG).show()
            return
        }
        val intent = Intent(this, OverlayService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }
}
