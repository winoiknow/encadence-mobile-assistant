package com.homelab.voiceassistant.tools

import android.Manifest
import android.content.ActivityNotFoundException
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
import com.homelab.voiceassistant.ui.TurnUi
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
            "show_map" -> showMap(args)
            "open_url" -> openUrl(args)
            else -> err("unknown tool: $tool")
        }
    } catch (t: Throwable) {
        Log.e(TAG, "tool '$tool' failed: ${t.message}", t)
        err(t.message ?: "tool failed")
    }

    private fun lookupContact(args: JsonObject): JsonObject {
        if (!granted(Manifest.permission.READ_CONTACTS)) return err("READ_CONTACTS not granted")
        val query = args.str("query") ?: return err("missing 'query'")
        // Exact-substring pass first; only if it's empty do we widen to fuzzy/phonetic candidates,
        // which exists so STT misspellings ("Philip Zaprazelka" for contact "Phillip Zaprzalka") can
        // still be surfaced for the model to disambiguate verbally. Kept to lookup_contact on purpose
        // — place_call/send_sms stay exact so a fuzzy guess never auto-dials/texts the wrong person.
        var rows = contactsMatching(query)
        val fuzzy = rows.isEmpty()
        if (fuzzy) rows = fuzzyContacts(query)
        val matches = buildJsonArray {
            rows.forEach { (type, name, number) ->
                addJsonObject {
                    put("name", name)
                    put("number", number)
                    put("type", Phone.getTypeLabel(appContext.resources, type, "").toString())
                }
            }
        }
        Log.i(TAG, "lookup_contact: '$query' -> ${rows.size} match(es)${if (fuzzy) " (fuzzy)" else ""}")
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
        // Dedupe: the deterministic on-device shortcut and the agent may both fire for one utterance.
        if (!claimAction("place_call", number)) {
            Log.i(TAG, "place_call: deduped (already dialing $number)")
            return buildJsonObject { put("ok", true); put("dialed", number); put("deduped", true) }
        }
        // Cancel-window: dial immediately but give the user a few seconds to abort by hand.
        if (!confirm("Calling ${label ?: number}…")) {
            releaseClaim("place_call", number)
            return err("cancelled by user")
        }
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
        if (!MessageGuard.shared.allows("$toArg $label", body)) {
            Log.i(TAG, "send_sms: refused, not the user's words")
            return err(MessageGuard.REFUSAL)
        }
        if (!claimAction("send_sms", number)) {
            Log.i(TAG, "send_sms: deduped (already texting $number)")
            return buildJsonObject { put("ok", true); put("to", number); put("deduped", true) }
        }
        if (!confirm("Texting $label…")) {
            releaseClaim("send_sms", number)
            return err("cancelled by user")
        }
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

    /**
     * Atomically claim a destructive action on [target] for [tool]. Returns true for the first caller
     * within [DEDUP_WINDOW_MS] and false for any repeat — guarding against the deterministic
     * on-device shortcut and the agent's webhook both firing for one utterance. Claimed *before* the
     * cancel-window so a repeat that arrives during the window is still suppressed; [releaseClaim]
     * undoes it if the user cancels, so a deliberate retry isn't blocked. The lock is the shared
     * companion map, so the claim holds across the separate ToolRouter instances each path uses.
     */
    private fun claimAction(tool: String, target: String): Boolean {
        val key = "$tool:$target"
        val now = System.currentTimeMillis()
        synchronized(recentActions) {
            val last = recentActions[key]
            if (last != null && now - last < DEDUP_WINDOW_MS) return false
            recentActions[key] = now
            return true
        }
    }

    private fun releaseClaim(tool: String, target: String) {
        synchronized(recentActions) { recentActions.remove("$tool:$target") }
    }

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
        return openApp(intent, "Opening directions", dest, "Maps")
    }

    /** Show a place, a search, or exact coordinates in the maps app, without starting directions. */
    private fun showMap(args: JsonObject): JsonObject {
        val query = args.str("query")?.trim().orEmpty()
        val lat = args.str("latitude")?.toDoubleOrNull()
        val lon = args.str("longitude")?.toDoubleOrNull()
        val uri = when {
            lat != null && lon != null -> {
                if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return err("coordinates out of range")
                "geo:$lat,$lon?q=$lat,$lon" + if (query.isNotEmpty()) "(${Uri.encode(query)})" else ""
            }
            query.isNotEmpty() -> "geo:0,0?q=${Uri.encode(query)}"
            else -> return err("provide 'query', or 'latitude' and 'longitude'")
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return openApp(intent, "Opening Maps", query.ifEmpty { "$lat, $lon" }, "Maps")
    }

    /**
     * Open a web page. The agent may be relaying a link from content it read, so only plain web links
     * are accepted (no intent:, file:, tel: …) and the real host is what the user is shown.
     */
    private fun openUrl(args: JsonObject): JsonObject {
        val raw = args.str("url")?.trim() ?: return err("missing 'url'")
        val uri = runCatching { java.net.URI(raw) }.getOrNull() ?: return err("not a valid URL")
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return err("only http and https links can be opened")
        val host = uri.host
        if (host.isNullOrBlank() || uri.rawUserInfo != null) return err("not a valid web address")
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri.toASCIIString()).normalizeScheme())
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return openApp(intent, "Opening web page", host, "the web page")
    }

    /**
     * Launch another app from a turn: announce it with a cancel countdown, then shrink the assistant
     * to its orb. While the phone is locked the app couldn't be seen, so offer it on unlock instead.
     */
    private fun openApp(intent: Intent, title: String, detail: String, label: String): JsonObject {
        fun launch() { appContext.startActivity(intent); TurnUi.onOpened(label, intent) }
        if (TurnUi.isLocked(appContext)) {
            val offered = TurnUi.offerAfterUnlock(title, detail) {
                runCatching { launch() }.onFailure { Log.w(TAG, "open after unlock failed: ${it.message}") }
            }
            if (!offered) return err("the phone is locked")
            return buildJsonObject { put("ok", true); put("status", "waiting_for_unlock") }
        }
        val windowMs = WebhookConfig(appContext).confirmDestructiveMs
        val go = TurnUi.confirmOpen(title, detail, windowMs)
            ?: ActionConfirm.await(appContext, "$title: $detail", windowMs) // no turn on screen
        if (!go) return err("cancelled by user")
        return try {
            launch()
            buildJsonObject { put("ok", true); put("status", "opened") }
        } catch (e: ActivityNotFoundException) {
            err("no app installed that can open this")
        }
    }

    data class Contact(val name: String, val number: String)

    private data class ParsedQuery(val candidates: List<String>, val wantedType: Int?)

    /**
     * Decompose a spoken contact reference the way models (and people) phrase it: detect + strip a
     * number-type **label** ("Mom mobile", "Mom's mobile", "Moms mobile") and possessives, and build
     * progressively looser name candidates (raw → stripped → without a trailing s). A plain
     * `DISPLAY_NAME LIKE '%Mom mobile%'` would never match, so the ladder is what makes it resolve.
     */
    private fun parseContactQuery(query: String): ParsedQuery {
        var wantedType: Int? = null
        val nameWords = query.trim().split(Regex("\\s+")).filter { w ->
            val key = w.lowercase().trim('.', ',', '!', '?', '\'', '’')
            val t = TYPE_LABELS[key]
            if (t != null && wantedType == null) { wantedType = t; false } else t == null
        }
        val bare = nameWords.joinToString(" ").removeSuffix("'s").removeSuffix("’s").trim()
        // Loosest last; LinkedHashSet de-dupes when stripping was a no-op.
        val candidates = linkedSetOf(query.trim(), bare, bare.trimEnd('s', 'S')).filter { it.isNotBlank() }
        return ParsedQuery(candidates.toList(), wantedType)
    }

    /**
     * Resolve a spoken contact reference to a single number (first/type-preferred match). Used by the
     * destructive tools where the agent has already decided who to contact.
     */
    private fun resolveContact(query: String): Contact? {
        val p = parseContactQuery(query)
        for (q in p.candidates) {
            val rows = contactsMatching(q)
            if (rows.isEmpty()) continue
            val chosen = p.wantedType?.let { wt -> rows.firstOrNull { it.first == wt } } ?: rows.first()
            return Contact(chosen.second, chosen.third)
        }
        return null
    }

    /**
     * Like [resolveContact] but returns a contact **only when the match is unambiguous** — exactly
     * one distinct person. Returns null if nothing matches OR if several different people do. The
     * deterministic on-device intent shortcut uses this so it never auto-dials/texts a guess when the
     * spoken name is ambiguous (those cases fall through to the agent's `lookup_contact`).
     */
    fun uniqueContact(query: String): Contact? {
        val p = parseContactQuery(query)
        for (q in p.candidates) {
            val rows = contactsMatching(q)
            if (rows.isEmpty()) continue
            if (rows.map { it.second.lowercase() }.distinct().size != 1) return null // ambiguous
            val chosen = p.wantedType?.let { wt -> rows.firstOrNull { it.first == wt } } ?: rows.first()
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

    /**
     * Fuzzy/phonetic fallback for [lookupContact]: scan every contact and keep the ones whose name
     * tokens approximately match the query tokens (edit-distance ≤2 or matching Soundex), so an STT
     * misspelling still surfaces the right person as a *candidate* to disambiguate. Deliberately
     * NOT wired into the call/SMS resolvers — a loose match must never auto-act on a destructive tool.
     */
    private fun fuzzyContacts(query: String): List<Triple<Int, String, String>> {
        val qTokens = tokenize(query)
        if (qTokens.isEmpty()) return emptyList()
        val scored = ArrayList<Pair<Triple<Int, String, String>, Double>>()
        appContext.contentResolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.TYPE, Phone.DISPLAY_NAME, Phone.NUMBER),
            null, null, null,
        )?.use { c ->
            val ti = c.getColumnIndexOrThrow(Phone.TYPE)
            val ni = c.getColumnIndexOrThrow(Phone.DISPLAY_NAME)
            val nu = c.getColumnIndexOrThrow(Phone.NUMBER)
            while (c.moveToNext()) {
                val name = c.getString(ni) ?: continue
                val nTokens = tokenize(name)
                if (nTokens.isEmpty()) continue
                var weighted = 0.0
                var weight = 0.0
                var best = 0.0
                for (qt in qTokens) {
                    val s = nTokens.maxOf { tokenSim(qt, it) }
                    // Length-weight: a distinctive long surname carries far more signal than a short
                    // common first name, so matching "Zaprzalka" should outweigh missing "Filip".
                    val w = qt.length.toDouble()
                    weighted += s * w
                    weight += w
                    if (s > best) best = s
                }
                val score = if (weight > 0) weighted / weight else 0.0
                // Average must clear the bar AND at least one token must match strongly, so a couple
                // of weak phonetic coincidences across a long name can't promote an unrelated contact.
                if (score >= FUZZY_MIN_SCORE && best >= FUZZY_MIN_STRONG) {
                    scored.add(Triple(c.getInt(ti), name, c.getString(nu)) to score)
                }
            }
        }
        return scored.sortedByDescending { it.second }.take(FUZZY_MAX_RESULTS).map { it.first }
    }

    private fun tokenize(s: String) =
        s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }

    /** Similarity of two lowercased name tokens in [0,1]: exact / prefix / edit-distance / phonetic. */
    private fun tokenSim(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.length >= 3 && b.length >= 3 && (a.startsWith(b) || b.startsWith(a))) return 0.9
        val d = levenshtein(a, b)
        val maxLen = maxOf(a.length, b.length)
        val editSim = if (d <= 2 && maxLen > 0) 0.6 + 0.3 * (1.0 - d.toDouble() / maxLen) else 0.0
        val phonSim = if (a.length >= 3 && b.length >= 3 && soundex(a) == soundex(b)) 0.8 else 0.0
        return maxOf(editSim, phonSim)
    }

    private fun levenshtein(a: String, b: String): Int {
        val m = a.length; val n = b.length
        if (m == 0) return n
        if (n == 0) return m
        var prev = IntArray(n + 1) { it }
        var curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[n]
    }

    /** Classic Soundex code (first letter + 3 digits); collapses like-sounding spellings. */
    private fun soundex(s: String): String {
        val up = s.uppercase().filter { it in 'A'..'Z' }
        if (up.isEmpty()) return ""
        fun code(c: Char): Char = when (c) {
            'B', 'F', 'P', 'V' -> '1'
            'C', 'G', 'J', 'K', 'Q', 'S', 'X', 'Z' -> '2'
            'D', 'T' -> '3'
            'L' -> '4'
            'M', 'N' -> '5'
            'R' -> '6'
            else -> '0' // vowels + H, W, Y are not coded
        }
        val sb = StringBuilder().append(up[0])
        var prev = code(up[0])
        for (i in 1 until up.length) {
            val c = up[i]
            val dcode = code(c)
            if (dcode != '0' && dcode != prev) sb.append(dcode)
            // H/W bridge two consonants (keep prev); vowels reset it so repeats get coded again.
            prev = if (c == 'H' || c == 'W') prev else dcode
            if (sb.length >= 4) break
        }
        return (sb.toString() + "000").substring(0, 4)
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(appContext, p) == PackageManager.PERMISSION_GRANTED

    private fun JsonObject.str(key: String) = this[key]?.jsonPrimitive?.contentOrNull

    private fun err(message: String) = buildJsonObject { put("ok", false); put("error", message) }

    companion object {
        private const val TAG = "ToolRouter"
        val TOOLS = listOf("lookup_contact", "place_call", "send_sms", "music_control", "navigate", "show_map", "open_url")

        // Fuzzy lookup_contact tuning: avg token similarity to keep a candidate, the strongest single
        // token it must contain, and how many candidates to return for verbal disambiguation.
        private const val FUZZY_MIN_SCORE = 0.6
        private const val FUZZY_MIN_STRONG = 0.8
        private const val FUZZY_MAX_RESULTS = 6

        /** Window in which a repeat of the same destructive action (tool+target) is suppressed. */
        private const val DEDUP_WINDOW_MS = 8_000L
        /** Process-wide last-acted timestamps by "tool:target"; shared by all ToolRouter instances. */
        private val recentActions = java.util.concurrent.ConcurrentHashMap<String, Long>()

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
