package com.homelab.voiceassistant.tools

import java.security.MessageDigest
import android.util.Log
import fi.iki.elonen.NanoHTTPD
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Token-secured HTTP server implementing the DEVICE_TOOLS.md contract. Hermes POSTs
 * `/tool/<name>` with `Authorization: Bearer <token>`; routes dispatch to [ToolRouter].
 * `GET /health` is unauthenticated for reachability checks.
 */
class WebhookServer(
    port: Int,
    private val token: String,
    private val router: ToolRouter,
) : NanoHTTPD(port) {

    private val json = Json { ignoreUnknownKeys = true }

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri
        if (session.method == Method.GET && uri == "/health") {
            return jsonResponse(Response.Status.OK, buildJsonObject {
                put("ok", true)
                putJsonArray("tools") { ToolRouter.TOOLS.forEach { add(it) } }
            })
        }

        val problem = authProblem(session.headers["authorization"])
        if (problem != null) {
            Log.w(TAG, "rejected ${session.method} $uri from ${session.remoteIpAddress}: $problem")
            return jsonResponse(Response.Status.UNAUTHORIZED, err("unauthorized"))
        }
        if (session.method != Method.POST || !uri.startsWith("/tool/")) {
            return jsonResponse(Response.Status.NOT_FOUND, err("not found"))
        }

        val tool = uri.removePrefix("/tool/")
        val body = HashMap<String, String>()
        runCatching { session.parseBody(body) }
        val args = try {
            json.parseToJsonElement(body["postData"] ?: "{}").jsonObject
        } catch (t: Throwable) {
            return jsonResponse(Response.Status.BAD_REQUEST, err("malformed JSON body"))
        }

        Log.i(TAG, "tool call: $tool")
        return jsonResponse(Response.Status.OK, router.handle(tool, args))
    }

    /** Null if the request is authorized, else why not. Describes the token sent, never reveals it. */
    private fun authProblem(header: String?): String? {
        if (header == null) return "no Authorization header"
        val sent = header.trim()
        if (!sent.startsWith("Bearer ", ignoreCase = true)) return "Authorization isn't 'Bearer <token>'"
        val given = sent.substring(7).trim()
        if (MessageDigest.isEqual(given.toByteArray(), token.toByteArray())) return null
        val shared = given.commonPrefixWith(token).length
        return "wrong token (${given.length} characters, expected ${token.length}; first $shared match)"
    }

    private fun jsonResponse(status: Response.IStatus, obj: JsonObject): Response =
        newFixedLengthResponse(status, "application/json", json.encodeToString(JsonObject.serializer(), obj))

    private fun err(message: String) = buildJsonObject { put("ok", false); put("error", message) }

    companion object { private const val TAG = "WebhookServer" }
}
