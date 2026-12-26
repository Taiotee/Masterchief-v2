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
    /** The phone's own Location switch. */
    fun switchedOn(c: Context) = LocationManagerCompat.isLocationEnabled(c.getSystemService(LocationManager::class.java))
    /** Android's "precise location": without it a place can be a mile or two off. */
    fun precise(c: Context) = has(c, Manifest.permission.ACCESS_FINE_LOCATION)
    /** "Allow all the time": without it Android gives nothing while Spartan isn't on the screen. */
    fun always(c: Context) = allowed(c) && has(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    /** A place found within the last [fresh] ms, or found now. [within]: metres it should be exact to; the best there is comes back when nothing is that exact. */
    @SuppressLint("MissingPermission")
    suspend fun find(c: Context, fresh: Long, within: Float = Float.MAX_VALUE): Location? {
        if (!allowed(c)) return null
        val lm = c.getSystemService(LocationManager::class.java)
        if (!LocationManagerCompat.isLocationEnabled(lm)) return null
        val exact = within < 1000
        val fused = if (android.os.Build.VERSION.SDK_INT >= 31) listOf(LocationManager.FUSED_PROVIDER) else emptyList()
        val all = if (exact) fused + LocationManager.GPS_PROVIDER + LocationManager.NETWORK_PROVIDER else listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        fun last() = (all + LocationManager.PASSIVE_PROVIDER).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < fresh }.let { l -> if (exact) l.minByOrNull { it.accuracy } else l.maxByOrNull { it.time } }
        last()?.takeIf { it.accuracy <= within }?.let { return it }
        var best: Location? = null
        for (p in all) {
            if (!runCatching { lm.isProviderEnabled(p) }.getOrDefault(false)) continue
            withTimeoutOrNull(if (exact && p == LocationManager.GPS_PROVIDER) 20_000L else 12_000L) {
                suspendCancellableCoroutine<Location?> { cont ->
                    runCatching { lm.getCurrentLocation(p, null, ContextCompat.getMainExecutor(c)) { if (cont.isActive) cont.resume(it) } }.onFailure { if (cont.isActive) cont.resume(null) }
                }
            }?.let { l -> if (l.accuracy <= within) return l; if (best.let { it == null || l.accuracy < it.accuracy }) best = l }
        }
        return best ?: last()
    }

    /** The part of town and the town, never the address ("Eagles Meadow, Wrexham"). */
    suspend fun area(c: Context): String? = withContext(Dispatchers.IO) {
        val l = find(c, 60 * 60_000L) ?: return@withContext null
        @Suppress("DEPRECATION")
        val a = runCatching { Geocoder(c, Locale.getDefault()).getFromLocation(l.latitude, l.longitude, 1)?.firstOrNull() }.getOrNull() ?: return@withContext null
        listOfNotNull(a.subLocality, a.locality ?: a.subAdminArea).distinct().joinToString(", ").ifBlank { null }
    }
}
