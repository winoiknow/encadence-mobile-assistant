package com.homelab.voiceassistant

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

/**
 * Phase 0 placeholder launcher.
 *
 * Its only job is to prove the toolchain end-to-end: `adb install -r app-debug.apk`
 * succeeds and the app launches on a GrapheneOS device. Phase 1 introduces the
 * VoiceInteractionService trio that makes this the selectable Digital assistant app;
 * this Activity becomes the settings/onboarding entry point from then on.
 */
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
    }
}
