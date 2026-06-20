/**
 * Voice interaction layer (Phase 1).
 *
 * Hosts the VoiceInteractionService trio that makes the app the selectable
 * "Digital assistant app" on GrapheneOS:
 *   - AssistantInteractionService  (VoiceInteractionService)
 *   - AssistantSessionService      (VoiceInteractionSessionService) -> AssistantSession
 *   - AssistantRecognitionService  (RecognitionService, minimal)
 * The assist trigger lands in AssistantSession.onShow.
 */
package com.homelab.voiceassistant.voice
