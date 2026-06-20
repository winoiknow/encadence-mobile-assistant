/**
 * Realtime speech-to-speech client (Phase 2).
 *
 * RealtimeClient: an OkHttp WebSocket to wss://<s2s-host>/v1/realtime implementing the
 * OpenAI-Realtime GA event protocol (session.update, input_audio_buffer.append,
 * output-audio deltas, function-call events). Pins the wire dialect to whatever the
 * server actually emits. Also home to ConversationController.startTurn(reason), the
 * entry point the voice and wake layers call to begin a turn.
 */
package com.homelab.voiceassistant.realtime
