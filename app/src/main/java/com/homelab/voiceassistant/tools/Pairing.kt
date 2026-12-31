package com.homelab.voiceassistant.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/** Pairs this phone with a device tools server, using the one-time code its admin makes. */
object Pairing {
    data class Invite(val server: String, val code: String)
    data class Paired(val server: String, val deviceId: String, val name: String, val token: String)

    /** For the user to read. */
    class PairingException(message: String) : Exception(message)

    /** Read the QR code's text: voiceassistant://pair?server=…&code=… Null if it isn't one. */
    fun parseInvite(text: String): Invite? = parse(text, "pair")

    /** The same for a setup code from the enCadence console: voiceassistant://setup?server=…&code=… */
    fun parseSetup(text: String): Invite? = parse(text, "setup")

    private fun parse(text: String, kind: String): Invite? {
        val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
        if (uri.scheme != "voiceassistant" || uri.host != kind) return null
        val query = uri.rawQuery.orEmpty().split("&").mapNotNull {
            val (k, v) = it.split("=", limit = 2).takeIf { p -> p.size == 2 } ?: return@mapNotNull null
            k to (runCatching { URLDecoder.decode(v, "UTF-8") }.getOrNull() ?: return null)
        }.toMap()
        return Invite(serverAddress(query["server"].orEmpty()) ?: return null, query["code"]?.ifBlank { null } ?: return null)
    }

    /** Tidy a server address: https only, no path, sign-in details or query. Null if it can't be used. */
    fun serverAddress(text: String): String? {
        val typed = text.trim().trimEnd('/')
        val uri = runCatching { URI(if ("://" in typed) typed else "https://$typed") }.getOrNull() ?: return null
        val host = uri.host ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null) return null
        if (!uri.rawPath.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null) return null
        return "https://${host.lowercase()}" + if (uri.port > 0) ":${uri.port}" else ""
    }

    /** Blocking. Throws [PairingException] with a message for the user. */
    fun pair(server: String, code: String): Paired {
        // Redirects off: the code must go only to the server the user agreed to.
        val http = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).followRedirects(false).build()
        val body = buildJsonObject { put("code", code.trim()) }.toString().toRequestBody("application/json".toMediaType())
        try {
            http.newCall(Request.Builder().url("$server/pair").post(body).build()).execute().use { r ->
                when (r.code) {
                    200 -> {}
                    403 -> throw PairingException("That code is wrong, already used or expired. Ask for a new one.")
                    429 -> throw PairingException("Too many attempts. Wait a minute and try again.")
                    else -> throw PairingException("The server answered with an error (${r.code}). Check the address.")
                }
                val m: JsonObject = Json.parseToJsonElement(r.body!!.string()).jsonObject
                fun field(k: String) = m.getValue(k).jsonPrimitive.content
                return Paired(server, field("device_id"), field("name"), field("token"))
            }
        } catch (e: PairingException) {
            throw e
        } catch (e: IOException) {
            throw PairingException("Couldn't reach the server. Check the address and your connection.")
        } catch (e: Exception) {
            throw PairingException("That doesn't look like a device tools server.")
        }
    }
}
