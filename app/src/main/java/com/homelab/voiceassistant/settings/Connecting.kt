package com.homelab.voiceassistant.settings

import android.content.pm.ActivityInfo
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.config.ServerConfig
import com.homelab.voiceassistant.config.ToolsServerConfig
import com.homelab.voiceassistant.config.WebhookConfig
import com.homelab.voiceassistant.tools.Pairing
import com.homelab.voiceassistant.tools.Setup
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

/**
 * Connects this phone with a code: a setup code from the enCadence console for everything at once, or a pairing code
 * from a tools server for phone actions only. Make it while the activity is created; [onChange] runs after every change.
 */
class Connecting(private val activity: AppCompatActivity, private val onChange: () -> Unit) {
    private val server = ServerConfig(activity)
    private val toolsServer = ToolsServerConfig(activity)
    private val webhook = WebhookConfig(activity)

    private val scanner = activity.registerForActivityResult(ScanContract()) { result ->
        val text = result.contents ?: return@registerForActivityResult // backed out
        val setup = Pairing.parseSetup(text)
        val invite = Pairing.parseInvite(text)
        when {
            setup != null -> confirmSetup(setup)
            invite != null -> confirmPairing(invite)
            else -> activity.toast(R.string.tools_bad_qr)
        }
    }

    fun scan(prompt: Int) = scanner.launch(
        ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false)
            .setOrientationLocked(false).setPrompt(activity.getString(prompt)),
    )

    fun typeSetup() {
        val form = activity.layoutInflater.inflate(R.layout.dialog_setup_code, null)
        AlertDialog.Builder(activity).setTitle(R.string.connect_type).setView(form)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.connect_continue) { _, _ ->
                val address = Pairing.serverAddress(form.findViewById<EditText>(R.id.setupServer).text.toString())
                val code = form.findViewById<EditText>(R.id.setupCode).text.toString()
                when {
                    address == null -> activity.toast(R.string.tools_bad_server)
                    code.isBlank() -> activity.toast(R.string.connect_bad_code)
                    else -> confirmSetup(Pairing.Invite(address, code))
                }
            }.show()
    }

    /** A setup code can come from anyone, so name the server and what it will be able to do. */
    private fun confirmSetup(invite: Pairing.Invite) {
        val replaces = if (server.isConfigured || toolsServer.token != null) "\n\n" + activity.getString(R.string.connect_replaces) else ""
        AlertDialog.Builder(activity).setTitle(R.string.connect_title)
            .setMessage(activity.getString(R.string.connect_message, invite.server.removePrefix("https://")) + replaces)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.connect_do) { _, _ -> setUp(invite) }
            .show()
    }

    private fun setUp(invite: Pairing.Invite) = whileWaiting(R.string.connect_busy, {
        // Saved at once: the code works only once, and the key is never shown again.
        Setup.redeem(invite.server, invite.code).also { server.host = it.url; server.token = it.key; server.model = it.models.first() }
    }) { settings ->
        if (settings.models.size == 1) pairAfterSetup(settings) else {
            AlertDialog.Builder(activity).setTitle(R.string.connect_model).setCancelable(false)
                .setItems(settings.models.toTypedArray()) { _, i ->
                    server.model = settings.models[i]
                    pairAfterSetup(settings)
                }.show()
        }
    }

    private fun pairAfterSetup(settings: Setup.Settings) {
        onChange()
        val tools = settings.tools ?: return setupDone(R.string.connect_done_talk)
        whileWaiting(R.string.tools_pairing, {
            toolsServer.save(Pairing.pair(tools.server, tools.code))
            toolsServer.useServer = true
            webhook.enabled = true
        }, onProblem = { problem ->
            AlertDialog.Builder(activity).setMessage(activity.getString(R.string.connect_half, problem))
                .setNegativeButton(R.string.connect_later, null)
                .setPositiveButton(R.string.connect_again) { _, _ -> pairAfterSetup(settings) }
                .show()
        }) {
            PhoneSetup.restartTools(activity)
            onChange()
            setupDone(R.string.connect_done)
        }
    }

    private fun setupDone(message: Int) {
        val dialog = AlertDialog.Builder(activity)
        if (PhoneSetup.complete(activity)) dialog.setMessage(message).setPositiveButton(android.R.string.ok, null)
        else dialog.setMessage(activity.getString(message) + " " + activity.getString(R.string.connect_next))
            .setNegativeButton(R.string.connect_later, null)
            .setPositiveButton(R.string.permissions_title) { _, _ -> activity.open<PermissionsActivity>() }
        dialog.show()
    }

    /** A pairing code can come from anyone, so name the server and what it will be able to do. */
    fun confirmPairing(invite: Pairing.Invite) {
        AlertDialog.Builder(activity).setTitle(R.string.tools_pair_title)
            .setMessage(activity.getString(R.string.tools_pair_message, invite.server.removePrefix("https://")))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.tools_pair) { _, _ ->
                whileWaiting(R.string.tools_pairing, { toolsServer.save(Pairing.pair(invite.server, invite.code)) }) {
                    toolsServer.useServer = true
                    PhoneSetup.restartTools(activity)
                    onChange()
                }
            }.show()
    }

    /** Run [work] in the background behind a message. The screen can't turn meanwhile, which would lose the answer. */
    private fun <T> whileWaiting(message: Int, work: () -> T, onProblem: (String) -> Unit = ::tell, then: (T) -> Unit) {
        val before = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        val waiting = AlertDialog.Builder(activity).setMessage(message).setCancelable(false).show()
        Thread {
            val result = runCatching(work)
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                waiting.dismiss()
                activity.requestedOrientation = before
                result.onSuccess(then).onFailure {
                    onProblem(if (it is Pairing.PairingException) it.message!! else activity.getString(R.string.connect_not_stored, it.javaClass.simpleName))
                }
            }
        }.start()
    }

    private fun tell(message: String) {
        AlertDialog.Builder(activity).setMessage(message).setPositiveButton(android.R.string.ok, null).show()
    }
}
