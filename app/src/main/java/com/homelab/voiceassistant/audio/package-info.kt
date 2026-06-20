/**
 * Audio pipeline (Phase 2).
 *
 * Owns the single 48 kHz PCM16 mono `AudioRecord` capture source and the resamplers
 * mandated by DECISIONS.md decision 2:
 *   - 48 -> 24 kHz (exact 2:1 decimation) for the speech2speech send path.
 *   - 48 -> 16 kHz (exact 3:1 decimation) for the openWakeWord detector.
 * Both are integer ratios off the same source, so no fractional resampler is needed.
 * The 24 kHz playback `AudioTrack` lives here too (no playback-path resample).
 */
package com.homelab.voiceassistant.audio
