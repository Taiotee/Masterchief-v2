package com.masterchief.v2.phone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/** Where the phone is, only when something the user switched on needs it. */
internal object Where {
    private fun has(c: Context, p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED
    fun allowed(c: Context) = has(c, Manifest.permission.ACCESS_COARSE_LOCATION) || has(c, Manifest.permission.ACCESS_FINE_LOCATION)
    /** "Allow all the time": without it Android gives nothing while Spartan isn't on the screen. */
    fun always(c: Context) = allowed(c) && has(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    /** A place found within the last [fresh] ms, or found now. */
    @SuppressLint("MissingPermission")
    suspend fun find(c: Context, fresh: Long): Location? {
        if (!allowed(c)) return null
        val lm = c.getSystemService(LocationManager::class.java)
        if (!LocationManagerCompat.isLocationEnabled(lm)) return null
        val all = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        fun last() = (all + LocationManager.PASSIVE_PROVIDER).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
            ?.takeIf { System.currentTimeMillis() - it.time < fresh }
        last()?.let { return it }
        for (p in all) {
            if (!runCatching { lm.isProviderEnabled(p) }.getOrDefault(false)) continue
            withTimeoutOrNull(12_000) {
                suspendCancellableCoroutine<Location?> { cont ->
                    runCatching { lm.getCurrentLocation(p, null, ContextCompat.getMainExecutor(c)) { if (cont.isActive) cont.resume(it) } }.onFailure { if (cont.isActive) cont.resume(null) }
                }
            }?.let { return it }
        }
        return null
    }

    /** The part of town and the town, never the address ("Eagles Meadow, Wrexham"). */
    suspend fun area(c: Context): String? = withContext(Dispatchers.IO) {
        val l = find(c, 60 * 60_000L) ?: return@withContext null
        @Suppress("DEPRECATION")
        val a = runCatching { Geocoder(c, Locale.getDefault()).getFromLocation(l.latitude, l.longitude, 1)?.firstOrNull() }.getOrNull() ?: return@withContext null
        listOfNotNull(a.subLocality, a.locality ?: a.subAdminArea).distinct().joinToString(", ").ifBlank { null }
    }
}
