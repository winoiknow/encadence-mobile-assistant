package com.homelab.voiceassistant

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.homelab.voiceassistant.config.ServerConfig
import com.homelab.voiceassistant.config.WakeConfig
import com.homelab.voiceassistant.wake.WakeModelStore
import com.homelab.voiceassistant.wake.WakeWordService

/**
 * On-device settings: speech2speech server ([ServerConfig]) and wake word ([WakeConfig]).
 * Both are per-user data stored on the device — nothing is baked into the APK. The wake model
 * is the bundled built-in or a custom .onnx imported via file pick or URL download, copied into
 * app-private storage and validated. Saving reloads the wake detector.
 */
class MainActivity : AppCompatActivity() {

    private val server by lazy { ServerConfig(this) }
    private val wake by lazy { WakeConfig(this) }
    private val store by lazy { WakeModelStore(this) }

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importCustom { store.importFromUri(uri, displayName(uri)) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val host = findViewById<EditText>(R.id.host)
        val model = findViewById<EditText>(R.id.model)
        val token = findViewById<EditText>(R.id.token)
        val wakeEnabled = findViewById<Switch>(R.id.wakeEnabled)
        val mode = findViewById<RadioGroup>(R.id.wakeMode)
        val url = findViewById<EditText>(R.id.wakeUrl)
        val threshold = findViewById<SeekBar>(R.id.threshold)
        val thresholdLabel = findViewById<TextView>(R.id.thresholdLabel)

        host.setText(server.host)
        model.setText(server.model)
        token.setText(server.token)

        wakeEnabled.isChecked = wake.enabled
        wakeEnabled.setOnCheckedChangeListener { _, checked ->
            wake.enabled = checked
            if (checked) WakeWordService.start(this) else WakeWordService.stop(this)
            toast(if (checked) "Wake detection on" else "Wake detection off")
        }

        mode.check(if (wake.mode == WakeConfig.MODE_CUSTOM) R.id.rbCustom else R.id.rbBuiltin)
        threshold.progress = (wake.threshold * 100).toInt()
        thresholdLabel.text = thresholdText(threshold.progress)
        threshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                thresholdLabel.text = thresholdText(p)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        refreshWakeStatus()

        findViewById<Button>(R.id.importUrl).setOnClickListener {
            val u = url.text.toString().trim()
            if (u.isEmpty()) { toast("Enter a model URL first"); return@setOnClickListener }
            importCustom { store.downloadFromUrl(u) }
        }
        findViewById<Button>(R.id.pickFile).setOnClickListener {
            pickFile.launch(arrayOf("*/*"))
        }

        findViewById<Button>(R.id.save).setOnClickListener {
            server.host = host.text.toString()
            server.model = model.text.toString()
            server.token = token.text.toString()
            wake.mode = if (mode.checkedRadioButtonId == R.id.rbCustom) {
                WakeConfig.MODE_CUSTOM
            } else {
                WakeConfig.MODE_BUILTIN
            }
            wake.threshold = threshold.progress / 100f
            if (wake.enabled) WakeWordService.reload(this) else WakeWordService.stop(this)
            toast(getString(R.string.saved))
        }
    }

    /** Run an import on a background thread; on success switch to custom mode and reload. */
    private fun importCustom(action: () -> WakeModelStore.ImportResult) {
        toast(getString(R.string.wake_importing))
        Thread {
            val result = action()
            runOnUiThread {
                if (result.ok) {
                    wake.mode = WakeConfig.MODE_CUSTOM
                    wake.customName = WakeModelStore.CUSTOM_NAME
                    findViewById<RadioGroup>(R.id.wakeMode).check(R.id.rbCustom)
                    refreshWakeStatus()
                    if (wake.enabled) WakeWordService.reload(this)
                    toast(getString(R.string.wake_imported))
                } else {
                    toast(result.error ?: "Import failed")
                }
            }
        }.start()
    }

    private fun refreshWakeStatus() {
        val status = findViewById<TextView>(R.id.wakeStatus)
        val hasCustom = wake.customName != null
        status.text = getString(if (hasCustom) R.string.wake_custom_active else R.string.wake_no_custom)
    }

    private fun displayName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private fun thresholdText(progress: Int) = "Detection threshold: %.2f".format(progress / 100f)

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
