package com.homelab.voiceassistant

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.homelab.voiceassistant.config.ServerConfig

/**
 * On-device server configuration. The s2s host/model/token are per-user data entered here
 * and stored in app preferences ([ServerConfig]) — not baked into the APK. Phase 6 expands
 * this into a fuller onboarding/settings surface (test-connection, permission status, etc.).
 */
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val config = ServerConfig(this)
        val host = findViewById<EditText>(R.id.host)
        val model = findViewById<EditText>(R.id.model)
        val token = findViewById<EditText>(R.id.token)

        host.setText(config.host)
        model.setText(config.model)
        token.setText(config.token)

        findViewById<Button>(R.id.save).setOnClickListener {
            config.host = host.text.toString()
            config.model = model.text.toString()
            config.token = token.text.toString()
            Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
        }
    }
}
