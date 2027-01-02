package com.masterchief.v2.drive

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Reads a ride: where it stopped, and whether it was a car or a bus or train. Buses halt at bus stops, trains run on rails,
 * and only cars stop inside car parks. No Android code: RideRulesTest checks it on every build.
 */
internal object RideRules {
    /** [speed] in metres a second, [acc] in metres. */
    data class P(val t: Long, val lat: Double, val lon: Double, val speed: Double, val acc: Double = 10.0)
    data class Spot(val t: Long, val lat: Double, val lon: Double)
    enum class Verdict { CAR, PUBLIC, UNSURE }

    /** Faster than anyone walks. */
    private const val DRIVING = 2.8
    /** Fast enough (22 km/h) to be sure it was a vehicle at all. */
    private const val RIDE = 6.0
    /** Still sitting in it: could be waiting for someone, a drive-through or a space, so this long first. */
    const val SEATED = 180_000L
    /** Out of the car: enough steps that it isn't the phone being picked up or a bumpy road. */
    private const val STEPS = 15
    private const val MOMENT = 20_000L
    /** The beginning of a ride is often home: that part is never sent anywhere. */
    const val PRIVATE = 400
    /** A ride that began this near the car may well have been in it: noticing a ride takes a minute or two. */
    const val NEAR = 1500

    // ---------------------------------------------------------------- places

    fun meters(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double =
        hypot((bLat - aLat) * 111_195.0, (bLon - aLon) * 111_195.0 * cos((aLat + bLat) / 2 * PI / 180))

    /** Metres from a spot to a shape: 0 inside a closed one, otherwise to its nearest edge. */
    fun distance(lat: Double, lon: Double, shape: List<Pair<Double, Double>>): Double {
        if (shape.isEmpty()) return Double.MAX_VALUE
        val k = 111_195.0 * cos(lat * PI / 180)
        val xy = shape.map { (it.second - lon) * k to (it.first - lat) * 111_195.0 }
        if (xy.size == 1) return hypot(xy[0].first, xy[0].second)
        var inside = false; var best = Double.MAX_VALUE
        for (i in 0 until xy.size - 1) {
            val (ax, ay) = xy[i]; val (bx, by) = xy[i + 1]
            if ((ay > 0) != (by > 0) && 0 < (bx - ax) * (0 - ay) / (by - ay) + ax) inside = !inside
            val dx = bx - ax; val dy = by - ay; val len = dx * dx + dy * dy
            val f = if (len == 0.0) 0.0 else ((-ax * dx - ay * dy) / len).coerceIn(0.0, 1.0)
            best = minOf(best, hypot(ax + f * dx, ay + f * dy))
        }
        val closed = shape.size > 3 && shape.first() == shape.last()
        return if (closed && inside) 0.0 else best
    }

    // ---------------------------------------------------------------- the ride

    /** Only fixes good enough to go by. */
    fun good(p: P) = p.acc <= 60
    fun rode(ps: List<P>) = ps.count { it.speed >= RIDE } >= 2
    private fun lastDriven(ps: List<P>) = ps.indexOfLast { it.speed >= DRIVING }

    /** Where and when the vehicle came to rest: not where the user has walked to since. */
    fun stop(ps: List<P>): Spot? {
        if (!rode(ps)) return null
        val i = lastDriven(ps)
        // the first fix after it that is close by; in an underground car park there is none
        val s = ps.getOrNull(i + 1)?.takeIf { meters(ps[i].lat, ps[i].lon, it.lat, it.lon) < 120 && it.t - ps[i].t < 60_000 } ?: ps[i]
        return Spot(s.t, s.lat, s.lon)
    }
    fun still(ps: List<P>, now: Long): Long = if (!rode(ps)) 0 else now - ps[lastDriven(ps)].t

    /** When it last drove, to count the steps since. */
    fun drove(ps: List<P>): Long = if (!rode(ps)) 0 else ps[lastDriven(ps)].t
    /** Parked rather than pausing: they've got out and walked, or have been sitting there for a while. */
    fun settled(still: Long, steps: Int) = still >= SEATED || still >= MOMENT && steps >= STEPS

    /** Out of the car and not just back in: worth a word wherever it is, without waiting for Android to call the ride over. */
    fun out(still: Long, steps: Int) = still >= 120_000L && steps >= STEPS

    private fun far(ps: List<P>, p: P) = meters(ps[0].lat, ps[0].lon, p.lat, p.lon) > PRIVATE

    /** Where it halted on the way, the last eight, without the beginning and the end. */
    fun halts(ps: List<P>): List<Spot> {
        val end = stop(ps) ?: return emptyList()
        val out = mutableListOf<Spot>(); var run = mutableListOf<P>()
        fun close() {
            if (run.size >= 2 && run.last().t - run.first().t >= 8_000) {
                val m = run[run.size / 2]
                if (far(ps, m) && meters(m.lat, m.lon, end.lat, end.lon) > 80 && (out.isEmpty() || meters(out.last().lat, out.last().lon, m.lat, m.lon) > 40)) out += Spot(m.t, m.lat, m.lon)
            }
            run = mutableListOf()
        }
        for (p in ps) { if (p.t >= end.t) break; if (p.speed < 1.0) run += p else close() }
        close()
        return out.takeLast(8)
    }

    /** Up to six spots along the way at speed, to see whether they lie on rails. */
    fun moving(ps: List<P>): List<Spot> {
        val m = ps.filter { it.speed > 8 && far(ps, it) }
        return if (m.size <= 6) m.map { Spot(it.t, it.lat, it.lon) } else (0 until 6).map { m[it * (m.size - 1) / 5] }.map { Spot(it.t, it.lat, it.lon) }
    }

    /**
     * [bus]: for every halt, was it at a bus stop? [rail]: for every moving spot, was it on rails?
     * [inside]: did it end inside a car park? [endAtBus]: did it end at a bus stop?
     */
    fun verdict(bus: List<Boolean>, rail: List<Boolean>, inside: Boolean, endAtBus: Boolean): Verdict {
        val stops = bus.count { it }
        return when {
            rail.size >= 3 && rail.count { it } >= rail.size * 0.6 -> Verdict.PUBLIC
            bus.size >= 3 && stops >= bus.size * 0.6 -> Verdict.PUBLIC
            // park and ride: the bus stop is in the car park
            endAtBus && stops > 0 && stops * 2 >= bus.size -> Verdict.PUBLIC
            inside -> Verdict.CAR
            endAtBus || stops * 3 > bus.size -> Verdict.UNSURE
            else -> Verdict.CAR
        }
    }
}
