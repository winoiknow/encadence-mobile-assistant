package com.homelab.voiceassistant.tools

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telephony.SmsManager
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.homelab.voiceassistant.config.WebhookConfig
import com.homelab.voiceassistant.ui.ActionConfirm
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Executes device actions for the webhook server (Phase 4). Each handler maps a tool name + JSON
 * args (per DEVICE_TOOLS.md) to an Android action and returns a JSON result. Permissions must be
 * pre-granted (webhooks have no foreground Activity to prompt from; in-app grant flow is Phase 6).
 */
class ToolRouter(private val appContext: Context) {

    fun handle(tool: String, args: JsonObject): JsonObject = try {
        when (tool) {
            "lookup_contact" -> lookupContact(args)
            "place_call" -> placeCall(args)
            "send_sms" -> sendSms(args)
            "music_control" -> musicControl(args)
            "navigate" -> navigate(args)
            else -> err("unknown tool: $tool")
        }
    } catch (t: Throwable) {
        Log.e(TAG, "tool '$tool' failed: ${t.message}", t)
        err(t.message ?: "tool failed")
    }

    private fun lookupContact(args: JsonObject): JsonObject {
        if (!granted(Manifest.permission.READ_CONTACTS)) return err("READ_CONTACTS not granted")
        val query = args.str("query") ?: return err("missing 'query'")
        val matches = buildJsonArray {
            appContext.contentResolver.query(
                Phone.CONTENT_URI,
                arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE),
                "${Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$query%"), Phone.DISPLAY_NAME,
            )?.use { c ->
                val ni = c.getColumnIndexOrThrow(Phone.DISPLAY_NAME)
                val nu = c.getColumnIndexOrThrow(Phone.NUMBER)
                val ti = c.getColumnIndexOrThrow(Phone.TYPE)
                while (c.moveToNext()) addJsonObject {
                    put("name", c.getString(ni))
                    put("number", c.getString(nu))
                    put("type", Phone.getTypeLabel(appContext.resources, c.getInt(ti), "").toString())
                }
            }
        }
        return buildJsonObject { put("ok", true); put("matches", matches) }
    }

    private fun placeCall(args: JsonObject): JsonObject {
        if (!granted(Manifest.permission.CALL_PHONE)) return err("CALL_PHONE not granted")
        val name = args.str("name")
        var number = args.str("number")
        var label = name
        if (number.isNullOrBlank()) {
            val n = name ?: return err("provide 'number' or 'name'")
            val resolved = resolveContact(n)
            if (resolved == null) {
                Log.i(TAG, "place_call: no contact match for '$n'")
                return err("no contact match for '$n'")
            }
            number = resolved.number
            label = resolved.name
            Log.i(TAG, "place_call: resolved '$n' -> ${resolved.name}")
        }
        // Cancel-window: dial immediately but give the user a few seconds to abort by hand.
        if (!confirm("Calling ${label ?: number}…")) return err("cancelled by user")
        appContext.startActivity(
            Intent(Intent.ACTION_CALL, Uri.parse("tel:$number"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return buildJsonObject { put("ok", true); put("dialed", number) }
    }

    private fun sendSms(args: JsonObject): JsonObject {
        if (!granted(Manifest.permission.SEND_SMS)) return err("SEND_SMS not granted")
        val toArg = args.str("to") ?: return err("missing 'to'")
        val body = args.str("body") ?: return err("missing 'body'")
        // "to" may be a number or a contact name (resolved like place_call, tolerant of labels).
        var label = toArg
        val number = if (looksLikeNumber(toArg)) {
            toArg
        } else {
            val c = resolveContact(toArg) ?: return err("no contact match for '$toArg'")
            label = c.name
            c.number
        }
        if (!confirm("Texting $label…")) return err("cancelled by user")
        val sms = appContext.getSystemService(SmsManager::class.java)
        sms.sendTextMessage(number, null, body, null, null)
        return buildJsonObject { put("ok", true); put("to", number) }
    }

    /** True if [s] is a dial-able number (digits plus the usual phone punctuation), not a name. */
    private fun looksLikeNumber(s: String): Boolean {
        val digits = s.count { it.isDigit() }
        return digits >= 3 && s.all { it.isDigit() || it in "+()-. " }
    }

    /** Show the cancel-window for a destructive action; true = proceed, false = user cancelled. */
    private fun confirm(message: String): Boolean =
        ActionConfirm.await(appContext, message, WebhookConfig(appContext).confirmDestructiveMs)

    private fun musicControl(args: JsonObject): JsonObject {
        val keyCode = when (args.str("action")) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> return err("action must be play|pause|next|previous")
        }
        val am = appContext.getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return buildJsonObject { put("ok", true) }
    }

    private fun navigate(args: JsonObject): JsonObject {
        val dest = args.str("destination") ?: return err("missing 'destination'")
        val encoded = Uri.encode(dest)
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$encoded"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val intent = if (nav.resolveActivity(appContext.packageManager) != null) {
            nav
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(appContext.packageManager) == null) {
            return err("no maps app to handle navigation (install Organic Maps / OsmAnd)")
        }
        appContext.startActivity(intent)
        return buildJsonObject { put("ok", true) }
    }

    private data class Contact(val name: String, val number: String)

    /**
     * Resolve a spoken contact reference to a number, tolerant of how the LLM phrases it. Models
     * often pass the number-type **label** ("Mom mobile", "Mom's mobile", "Moms mobile") instead of
     * the bare contact name, which a plain `DISPLAY_NAME LIKE '%Mom mobile%'` never matches. So we:
     *   1. detect + strip a type label (mobile/cell/home/work/…) and possessives from the query,
     *   2. try progressively looser name queries (raw → stripped → without a trailing s),
     *   3. when a label was given, prefer the number of that type (call Mom's *mobile* specifically).
     */
    private fun resolveContact(query: String): Contact? {
        var wantedType: Int? = null
        val nameWords = query.trim().split(Regex("\\s+")).filter { w ->
            val key = w.lowercase().trim('.', ',', '!', '?', '\'', '’')
            val t = TYPE_LABELS[key]
            if (t != null && wantedType == null) { wantedType = t; false } else t == null
        }
        val bare = nameWords.joinToString(" ").removeSuffix("'s").removeSuffix("’s").trim()
        // Loosest last; LinkedHashSet de-dupes when stripping was a no-op.
        val candidates = linkedSetOf(query.trim(), bare, bare.trimEnd('s', 'S')).filter { it.isNotBlank() }
        for (q in candidates) {
            val rows = contactsMatching(q)
            if (rows.isEmpty()) continue
            val chosen = wantedType?.let { wt -> rows.firstOrNull { it.first == wt } } ?: rows.first()
            return Contact(chosen.second, chosen.third)
        }
        return null
    }

    /** Contacts whose display name contains [name]: (type, displayName, number), ordered by name. */
    private fun contactsMatching(name: String): List<Triple<Int, String, String>> {
        val out = ArrayList<Triple<Int, String, String>>()
        appContext.contentResolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.TYPE, Phone.DISPLAY_NAME, Phone.NUMBER),
            "${Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$name%"), Phone.DISPLAY_NAME,
        )?.use { c ->
            val ti = c.getColumnIndexOrThrow(Phone.TYPE)
            val ni = c.getColumnIndexOrThrow(Phone.DISPLAY_NAME)
            val nu = c.getColumnIndexOrThrow(Phone.NUMBER)
            while (c.moveToNext()) out.add(Triple(c.getInt(ti), c.getString(ni), c.getString(nu)))
        }
        return out
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(appContext, p) == PackageManager.PERMISSION_GRANTED

    private fun JsonObject.str(key: String) = this[key]?.jsonPrimitive?.contentOrNull

    private fun err(message: String) = buildJsonObject { put("ok", false); put("error", message) }

    companion object {
        private const val TAG = "ToolRouter"
        val TOOLS = listOf("lookup_contact", "place_call", "send_sms", "music_control", "navigate")

        /** Number-type label words the model tacks onto a name ("Mom mobile") -> Phone.TYPE_*. */
        private val TYPE_LABELS = mapOf(
            "mobile" to Phone.TYPE_MOBILE, "cell" to Phone.TYPE_MOBILE, "cellphone" to Phone.TYPE_MOBILE,
            "cellular" to Phone.TYPE_MOBILE, "iphone" to Phone.TYPE_MOBILE,
            "home" to Phone.TYPE_HOME, "house" to Phone.TYPE_HOME,
            "work" to Phone.TYPE_WORK, "office" to Phone.TYPE_WORK, "business" to Phone.TYPE_WORK,
            "main" to Phone.TYPE_MAIN,
        )
    }
}
