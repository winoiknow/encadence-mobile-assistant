package com.homelab.voiceassistant.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.homelab.voiceassistant.config.LocationConfig

/**
 * Optional "near me" origin for the agent (v0.9, opt-in). Uses the **platform** [LocationManager]
 * only — never Play Services / FusedLocationProviderClient — to keep the Google-free posture, so it
 * works on a deGoogled GrapheneOS device.
 *
 * [warm] fires a fresh fix asynchronously (cached for this/next turn); [contextLine] returns the
 * freshest available fix formatted for session injection (coarse-rounded unless precise is on), or
 * null when sharing is off, permission is missing, or there's no recent fix. Reverse-geocoding /
 * POI search is intentionally left to the agent (the on-device Geocoder is typically absent on a
 * Google-free build), so we only ever emit coordinates + accuracy + age.
 */
object DeviceLocation {
    private const val TAG = "DeviceLocation"
    /** Never inject a fix older than this. */
    private const val MAX_AGE_MS = 15 * 60_000L

    data class Fix(val lat: Double, val lon: Double, val accuracyM: Float, val atElapsedMs: Long) {
        fun ageMs() = SystemClock.elapsedRealtime() - atElapsedMs
    }

    @Volatile private var cached: Fix? = null

    /** Kick off a fresh fix (async) to warm the cache. Non-blocking; safe to call every turn. */
    @SuppressLint("MissingPermission") // guarded by permitted()
    fun warm(context: Context) {
        val app = context.applicationContext
        if (!shareEnabled(app) || !permitted(app)) return
        val lm = app.getSystemService(LocationManager::class.java) ?: return
        val provider = bestProvider(lm) ?: return
        runCatching {
            lm.getCurrentLocation(provider, null, app.mainExecutor) { loc ->
                if (loc != null) {
                    cached = loc.toFix()
                    Log.i(TAG, "fix updated (±${loc.accuracy}m via $provider)")
                }
            }
        }.onFailure { Log.w(TAG, "getCurrentLocation failed: ${it.message}") }
    }

    /** A session-context line for the agent, or null if unavailable/disabled. */
    fun contextLine(context: Context): String? {
        val app = context.applicationContext
        val cfg = LocationConfig(app)
        val fix = best(app) ?: run {
            if (cfg.enabled) Log.i(TAG, "no fix to inject (permitted=${permitted(app)}, cached=${cached != null})")
            return null
        }
        // Privacy: log precision/age/accuracy only — never the coordinates.
        Log.i(TAG, "injecting location (precise=${cfg.precise}, age=${fix.ageMs() / 60_000L}min, ±${fix.accuracyM.toInt()}m)")
        val ageMin = fix.ageMs() / 60_000L
        val age = if (ageMin <= 0L) "just now" else "$ageMin min ago"
        val coords: String
        val acc: String
        if (cfg.precise) {
            coords = "lat %.5f, lon %.5f".format(fix.lat, fix.lon)
            acc = if (fix.accuracyM >= 0f) "accuracy ±%d m".format(fix.accuracyM.toInt()) else "accuracy unknown"
        } else {
            coords = "lat %.2f, lon %.2f".format(round2(fix.lat), round2(fix.lon))
            acc = "approximate (~1 km)"
        }
        return "User location (origin for \"near me\", nearby-place, recommendation, and directions " +
            "requests): $coords, $acc, fix $age. Treat as the user's current position — reverse-geocode " +
            "or search around it as needed; for navigation pass the chosen destination to the navigate tool."
    }

    /** Freshest of the warm cache or any provider's last-known fix, within the age cap. */
    @SuppressLint("MissingPermission") // guarded by permitted()
    private fun best(context: Context): Fix? {
        if (!shareEnabled(context) || !permitted(context)) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val candidates = ArrayList<Fix>()
        cached?.let { candidates.add(it) }
        for (p in providers(lm)) {
            runCatching { lm.getLastKnownLocation(p) }.getOrNull()?.let { candidates.add(it.toFix()) }
        }
        return candidates.maxByOrNull { it.atElapsedMs }?.takeIf { it.ageMs() <= MAX_AGE_MS }
    }

    private fun shareEnabled(context: Context) = LocationConfig(context).enabled

    private fun permitted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** Provider preference: platform fused (best), then GPS, then network — whichever are enabled. */
    private fun providers(lm: LocationManager): List<String> =
        listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { lm.allProviders.contains(it) }

    private fun bestProvider(lm: LocationManager): String? =
        providers(lm).firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }

    private fun Location.toFix(): Fix {
        val atElapsed = if (elapsedRealtimeNanos > 0) elapsedRealtimeNanos / 1_000_000L
        else SystemClock.elapsedRealtime() - maxOf(0L, System.currentTimeMillis() - time)
        return Fix(latitude, longitude, if (hasAccuracy()) accuracy else -1f, atElapsed)
    }

    private fun round2(v: Double) = Math.round(v * 100.0) / 100.0
}
