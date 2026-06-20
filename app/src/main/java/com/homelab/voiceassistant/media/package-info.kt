/**
 * Rich media control (Phase 4, optional).
 *
 * NotificationListenerService that, once the user grants Notification access, exposes
 * MediaSessionManager.getActiveSessions for metadata-aware, session-targeted transport
 * control. Only needed beyond the Tier 1 AudioManager.dispatchMediaKeyEvent path.
 */
package com.homelab.voiceassistant.media
