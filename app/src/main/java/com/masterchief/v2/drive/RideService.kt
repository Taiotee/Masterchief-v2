package com.masterchief.v2.drive

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.masterchief.v2.R
import com.masterchief.v2.phone.Where
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs from the moment Android notices a ride until it has ended, and never otherwise. The way is kept in memory only and
 * forgotten when it stops. [Parking] decides what a stop means.
 */
class RideService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val points = mutableListOf<RideRules.P>()
    private val began = System.currentTimeMillis()
    private var ended = false
    private var busy = false
    /** The stop that has been looked at, and whether it was the one. */
    private var looked = 0L
    /** The same stop once more when they've been out of the car for a while: now it counts anywhere, not only in a car park. */
    private var lookedOut = 0L
    private var parked: RideRules.Spot? = null
    /** When each step was taken. The sensor needs the "physical activity" permission, which parking asks for anyway. */
    private val steps = ArrayDeque<Long>()
    private val onStep = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) { steps.addLast(System.currentTimeMillis()); if (steps.size > 500) steps.removeFirst() }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private val onLocation = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            for (l in r.locations) {
                val last = points.lastOrNull()
                if (last != null && l.time <= last.t) continue
                val speed = if (l.hasSpeed()) l.speed.toDouble() else if (last == null) 0.0 else RideRules.meters(last.lat, last.lon, l.latitude, l.longitude) / ((l.time - last.t) / 1000.0)
                val p = RideRules.P(l.time, l.latitude, l.longitude, speed, l.accuracy.toDouble())
                if (RideRules.good(p)) points += p
            }
            // hours on the road: the older half is thinned out
            if (points.size > 2400) { val old = points.take(1200).filterIndexed { i, _ -> i % 2 == 0 }; val new = points.drop(1200); points.clear(); points += old; points += new }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (live === this) return START_NOT_STICKY
        val ch = com.masterchief.v2.sound.Tones.channel(this, "spartan_ride", "During a ride", NotificationManager.IMPORTANCE_LOW, com.masterchief.v2.sound.Sfx.NUDGE)
        val n = NotificationCompat.Builder(this, ch).setSmallIcon(R.drawable.ic_launcher_foreground).setContentTitle("On the move").setContentText("Watching for where you park. Stops when the ride does.")
            .setOngoing(true).setSilent(true).build()
        val up = runCatching { ServiceCompat.startForeground(this, 7971, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) }.isSuccess
        val on = up && Where.precise(this) && runCatching {
            LocationServices.getFusedLocationProviderClient(this).requestLocationUpdates(LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 8_000).setMinUpdateIntervalMillis(4_000).build(), onLocation, Looper.getMainLooper())
        }.isSuccess
        if (!on) { stopSelf(); return START_NOT_STICKY }
        live = this
        // without the sensor it goes by Android's word that they've got out, or by time
        runCatching { getSystemService(SensorManager::class.java).let { m -> m.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)?.let { m.registerListener(onStep, it, SensorManager.SENSOR_DELAY_NORMAL) } } }
        // by the clock, not by fixes: under ground there are none
        scope.launch { while (true) { delay(10_000); step() } }
        return START_NOT_STICKY
    }

    private suspend fun step() {
        if (busy) return
        val now = System.currentTimeMillis()
        val still = RideRules.still(points, now)
        val here = parked
        // only a set-down: they drove on
        if (here != null && still < 20_000 && RideRules.stop(points)?.let { RideRules.meters(here.lat, here.lon, it.lat, it.lon) > 200 } == true) {
            parked = null
            // a bus moving on leaves the user's own car where it is
            if (Parking.spot(applicationContext)?.let { RideRules.meters(here.lat, here.lon, it.lat, it.lon) < 150 } == true) Parking.gone(applicationContext)
        }
        val over = ended || still > 10 * ParkRules.MIN || (!RideRules.rode(points) && now - began > 15 * ParkRules.MIN) || now - began > 6 * 60 * ParkRules.MIN
        if (over && (parked != null || !RideRules.rode(points))) { stopSelf(); return }
        val walked = RideRules.drove(points).let { d -> steps.count { it > d } }
        if (!over && (parked != null || !RideRules.settled(still, walked))) return
        val out = over || RideRules.out(still, walked)
        val stop = RideRules.stop(points) ?: return
        if (!over && stop.t == (if (out) lookedOut else looked)) return
        busy = true
        try {
            val seen = points.toList()
            val done = withContext(Dispatchers.IO) { runCatching { Parking.stopped(applicationContext, seen, out) }.getOrDefault(false) }
            looked = stop.t; if (out) lookedOut = stop.t
            if (over) stopSelf() else if (done) parked = stop
        } finally { busy = false }
    }

    override fun onDestroy() {
        if (live === this) live = null
        runCatching { getSystemService(SensorManager::class.java).unregisterListener(onStep) }
        runCatching { LocationServices.getFusedLocationProviderClient(this).removeLocationUpdates(onLocation) }
        points.clear()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        @Volatile private var live: RideService? = null
        fun going() = live?.let { it.parked == null && !it.ended } == true

        /** Android allows this from the background because it has just told us about the ride. */
        fun start(c: Context) {
            live?.let { it.ended = false; return }
            if (Where.precise(c) && Where.always(c)) runCatching { ContextCompat.startForegroundService(c, Intent(c, RideService::class.java)) }
        }
        /** They've got out. False: this ride wasn't being followed. */
        fun end(): Boolean { val s = live ?: return false; if (!RideRules.rode(s.points)) { s.stopSelf(); return false }; s.ended = true; s.scope.launch { s.step() }; return true }
        /** The car's Bluetooth has told already. */
        fun drop() { live?.stopSelf() }
    }
}
