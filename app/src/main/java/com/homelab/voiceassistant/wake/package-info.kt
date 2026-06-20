/**
 * Wake word (Phase 3).
 *
 * WakeWordDetector interface with an openWakeWord (ONNX via onnxruntime-android)
 * implementation — DECISIONS.md decision 1. WakeWordService is the microphone
 * foreground service, started from a permitted starter (VoiceInteractionService.onReady
 * or a user-opened Activity). A single mic arbiter mediates wake vs. realtime capture so
 * the two paths never hold the mic at once. BootReceiver restarts the listener (Phase 5).
 * Keyword model files live in src/main/assets (ONNX only — never .tflite).
 */
package com.homelab.voiceassistant.wake
