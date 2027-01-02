package com.homelab.voiceassistant.settings

import android.os.Bundle
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.config.WakeConfig

/** When a turn starts and ends. Changes count from the next conversation. */
class TuningActivity : Page(R.layout.page_tuning, R.string.tuning_title) {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val wake = WakeConfig(this)
        findViewById<SettingRow>(R.id.vadEnabled).apply { isOn = wake.vadEnabled; onSwitch { wake.vadEnabled = it } }
        findViewById<SliderRow>(R.id.vadThreshold)
            .bind((wake.vadThreshold * 100).toInt(), { getString(R.string.vad_threshold_label, it / 100f) }) { wake.vadThreshold = it / 100f }
        findViewById<SliderRow>(R.id.followup)
            .bind(wake.followupGraceMs.toInt(), { getString(R.string.vad_followup_label, it) }) { wake.followupGraceMs = it.toLong() }
        findViewById<SliderRow>(R.id.hangover)
            .bind(wake.vadHangoverMs.toInt(), { getString(R.string.vad_hangover_label, it) }) { wake.vadHangoverMs = it.toLong() }
    }
}
