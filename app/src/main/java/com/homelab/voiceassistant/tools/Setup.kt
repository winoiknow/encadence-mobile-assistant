package com.homelab.voiceassistant.tools

import com.homelab.voiceassistant.tools.Pairing.PairingException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/** Gets everything this phone needs from the enCadence console, in exchange for a one-time setup code. */
object Setup {
    /** [tools] is null if the console has no tools server. */
    data class Settings(val name: String, val url: String, val key: String, val models: List<String>, val tools: Pairing.Invite?) {
        override fun toString() = "Settings($name)" // the key stays out of logs
    }

    /** Blocking. Throws [PairingException] with a message for the user. */
    fun redeem(server: String, code: String): Settings {
        // Redirects off: the code must go only to the server the user agreed to.
        // The console asks two other servers before it answers, so allow more time than for pairing.
        val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false).retryOnConnectionFailure(false).build()
        val body = buildJsonObject { put("code", code.trim()) }.toString().toRequestBody("application/json".toMediaType())
        try {
            http.newCall(Request.Builder().url("$server/api/setup").header("X-Encadence", "console").post(body).build()).execute().use { r ->
                val text = r.body!!.string()
                when (r.code) {
                    201 -> return read(text)
                    403 -> throw PairingException("That code is wrong, already used or expired. Ask for a new one.")
                    429 -> throw PairingException("Too many attempts. Wait a minute and try again.")
                    else -> throw PairingException(reason(text) ?: "The server answered with an error (${r.code}). Check the address.")
                }
            }
        } catch (e: PairingException) {
            throw e
        } catch (e: IOException) {
            throw PairingException("Couldn't reach the server. Check the address and your connection. If it still fails, ask for a new code.")
        } catch (e: Exception) {
            throw PairingException("That doesn't look like an enCadence server.")
        }
    }

    private fun read(text: String): Settings {
        val m = Json.parseToJsonElement(text).jsonObject
        fun JsonObject.text(k: String) = getValue(k).jsonPrimitive.content
        val realtime = m.getValue("realtime").jsonObject
        val url = realtime.text("url")
        val address = URI(url)
        // The key goes to this address, so never without encryption.
        require(address.scheme == "wss" && address.host != null && address.rawUserInfo == null)
        val models = realtime.getValue("models").jsonArray.map { it.jsonPrimitive.content }
        val key = realtime.text("key")
        require(models.isNotEmpty() && key.isNotBlank())
        val tools = (m["tools"] as? JsonObject)?.let {
            Pairing.Invite(requireNotNull(Pairing.serverAddress(it.text("server"))), it.text("code"))
        }
        return Settings(m.text("name"), url, key, models, tools)
    }

    private fun reason(text: String): String? = runCatching {
        Json.parseToJsonElement(text).jsonObject.getValue("error").jsonObject.getValue("message").jsonPrimitive.content.take(300)
    }.getOrNull()
}
