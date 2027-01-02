package com.homelab.voiceassistant.settings

import android.os.Bundle
import android.view.View
import android.widget.EditText
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.config.ServerConfig

/** The server for conversations. Kept on this phone only. */
class ServerActivity : Page(R.layout.page_server, R.string.settings_title) {
    private val server by lazy { ServerConfig(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        field(R.id.host).setText(server.host)
        field(R.id.model).setText(server.model)
        field(R.id.token).setText(server.token)
        field(R.id.instructions).setText(server.instructions)
        findViewById<View>(R.id.save).setOnClickListener { save() }
        onBackPressedDispatcher.addCallback(this) {
            if (!changed()) return@addCallback finish()
            AlertDialog.Builder(this@ServerActivity).setMessage(R.string.unsaved)
                .setNegativeButton(R.string.discard) { _, _ -> finish() }
                .setPositiveButton(R.string.action_save) { _, _ -> save() }
                .show()
        }
    }

    private fun field(id: Int) = findViewById<EditText>(id)
    private fun text(id: Int) = field(id).text.toString().trim()

    private fun changed() = text(R.id.host) != server.host || text(R.id.model) != server.model ||
        text(R.id.token) != server.token || text(R.id.instructions) != server.instructions

    private fun save() {
        server.host = text(R.id.host)
        server.model = text(R.id.model)
        server.token = text(R.id.token)
        server.instructions = text(R.id.instructions)
        toast(R.string.saved)
        finish() // the start screen shows whether it works
    }
}
