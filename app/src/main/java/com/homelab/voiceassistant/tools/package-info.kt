/**
 * Phone functions as model tools (Phase 4).
 *
 * ToolRouter dispatches model function calls to Android actions and replies with
 * function_call_output. Tools, built one at a time: lookup_contact, place_call,
 * send_sms, music_control (media keys), navigate (geo: / google.navigation:).
 * Baseline uses intents (ACTION_CALL, SmsManager) per DECISIONS.md decision 3; the
 * default dialer/SMS roles are a deferred Phase 4 stretch item.
 */
package com.homelab.voiceassistant.tools
