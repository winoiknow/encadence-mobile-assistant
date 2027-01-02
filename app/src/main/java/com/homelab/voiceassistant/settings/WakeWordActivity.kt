package com.homelab.voiceassistant.settings

import android.Manifest
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.format.DateFormat
import android.view.View
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.config.WakeConfig
import com.homelab.voiceassistant.wake.WakeModelStore
import com.homelab.voiceassistant.wake.WakeWordService
import java.io.File
import java.util.Date

/**
 * The wake word: the built-in one, or an openWakeWord model picked as a file or downloaded, which is checked and copied
 * into the app's own storage. Changes apply at once.
 */
class WakeWordActivity : Page(R.layout.page_wake, R.string.wake_section) {
    private val wake by lazy { WakeConfig(this) }
    private val store by lazy { WakeModelStore(this) }
    private val later = Handler(Looper.getMainLooper())
    private val reload = Runnable { if (wake.enabled) WakeWordService.reload(this) }

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) nameOf(uri).let { name -> importModel(name) { store.importFromUri(uri, name) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        findViewById<SettingRow>(R.id.wakeEnabled).apply {
            isOn = wake.enabled
            onSwitch { on -> wake.enabled = on; if (on) WakeWordService.start(context) else WakeWordService.stop(context) }
        }
        findViewById<RadioGroup>(R.id.wakeMode).apply {
            check(if (wake.mode == WakeConfig.MODE_CUSTOM) R.id.rbCustom else R.id.rbBuiltin)
            setOnCheckedChangeListener { _, id ->
                val mode = if (id == R.id.rbCustom) WakeConfig.MODE_CUSTOM else WakeConfig.MODE_BUILTIN
                if (mode != wake.mode) { wake.mode = mode; reloadSoon() }
            }
        }
        findViewById<View>(R.id.importUrl).setOnClickListener {
            val url = findViewById<EditText>(R.id.wakeUrl).text.toString().trim()
            if (url.isEmpty()) toast(R.string.wake_url_missing)
            else importModel(url.substringBefore('?').trimEnd('/').substringAfterLast('/').ifBlank { null }) { store.downloadFromUrl(url) }
        }
        findViewById<View>(R.id.pickFile).setOnClickListener { pickFile.launch(arrayOf("*/*")) }

        slider(R.id.threshold, (wake.threshold * 100).toInt(), { getString(R.string.wake_threshold_label, it / 100f) }) { wake.threshold = it / 100f }
        // 0 to 3 stands for 1 to 4 frames in a row.
        slider(R.id.debounce, wake.triggerFrames - 1, { getString(R.string.wake_debounce_label, it + 1) }) { wake.triggerFrames = it + 1 }
        slider(R.id.refractory, wake.refractoryMs.toInt(), { getString(R.string.wake_refractory_label, it) }) { wake.refractoryMs = it.toLong() }
        showModel()
    }

    override fun onResume() {
        super.onResume()
        val allowed = PhoneSetup.granted(this, Manifest.permission.RECORD_AUDIO)
        findViewById<SettingRow>(R.id.wakeEnabled).show(if (allowed) null else getString(R.string.wake_needs_microphone), R.color.status_to_do)
    }

    override fun onPause() {
        super.onPause()
        if (later.hasCallbacks(reload)) { later.removeCallbacks(reload); reload.run() }
    }

    private fun slider(id: Int, value: Int, describe: (Int) -> String, save: (Int) -> Unit) =
        findViewById<SliderRow>(id).bind(value, describe) { save(it); reloadSoon() }

    /** Sliding gives many values, and loading the model takes a moment. */
    private fun reloadSoon() { later.removeCallbacks(reload); later.postDelayed(reload, RELOAD_MS) }

    /** [label] is the name to show, since the model is always stored under [WakeModelStore.CUSTOM_NAME]. */
    private fun importModel(label: String?, import: () -> WakeModelStore.ImportResult) {
        toast(R.string.wake_importing)
        Thread {
            val result = import()
            if (result.ok) {
                wake.mode = WakeConfig.MODE_CUSTOM
                wake.customName = WakeModelStore.CUSTOM_NAME
                wake.customLabel = label
            }
            runOnUiThread {
                if (!result.ok) return@runOnUiThread toast(result.error ?: getString(R.string.wake_import_failed))
                reload.run()
                toast(R.string.wake_imported)
                if (isDestroyed) return@runOnUiThread
                findViewById<RadioGroup>(R.id.wakeMode).check(R.id.rbCustom)
                showModel()
            }
        }.start()
    }

    /** Read from the stored file, so that it shows what is really there. */
    private fun showModel() {
        val name = wake.customLabel ?: getString(R.string.wake_custom_unnamed)
        val file = File(store.customDir, WakeModelStore.CUSTOM_NAME)
        findViewById<TextView>(R.id.wakeStatus).text = when {
            wake.customName == null -> getString(R.string.wake_no_custom)
            !file.exists() -> getString(R.string.wake_custom_missing, name)
            else -> getString(R.string.wake_custom_loaded, name, (file.length() + 512) / 1024, DateFormat.getDateFormat(this).format(Date(file.lastModified())))
        }
    }

    private fun nameOf(uri: Uri): String? = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }

    private companion object { const val RELOAD_MS = 600L }
}
