package com.masterchief.v2.auto

import com.masterchief.v2.ai.Http
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLEncoder

/** Weather from Open-Meteo (free, no key). Only the city name is sent. */
object Weather {

    suspend fun today(city: String): String {
        if (city.isBlank()) return "No city set — set one in Systems → Automations (or tell me which city)."
        val geo = Http.get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + URLEncoder.encode(city.trim(), "UTF-8")).jsonObject
        val place = geo["results"]?.jsonArray?.firstOrNull()?.jsonObject ?: return "Couldn't find a place called \"$city\"."
        val lat = place["latitude"]!!.jsonPrimitive.doubleOrNull
        val lon = place["longitude"]!!.jsonPrimitive.doubleOrNull
        val name = place["name"]?.jsonPrimitive?.contentOrNull ?: city
        val w = Http.get(
            "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&timezone=auto&forecast_days=2" +
                "&current=temperature_2m,weather_code,wind_speed_10m" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"
        ).jsonObject
        val cur = w["current"]?.jsonObject
        val daily = w["daily"]?.jsonObject
        fun d(k: String, i: Int) = daily?.get(k)?.jsonArray?.getOrNull(i)?.jsonPrimitive
        val sb = StringBuilder("WEATHER $name: ")
        cur?.let { sb.append("now ${it.num("temperature_2m")}°C, ${describe(it["weather_code"]?.jsonPrimitive?.intOrNull)}, wind ${it.num("wind_speed_10m")} km/h. ") }
        for (i in 0..1) {
            sb.append(if (i == 0) "Today" else "Tomorrow").append(": ")
                .append(describe(d("weather_code", i)?.intOrNull)).append(", ")
                .append(d("temperature_2m_min", i)?.doubleOrNull?.toInt()).append("–")
                .append(d("temperature_2m_max", i)?.doubleOrNull?.toInt()).append("°C, rain chance ")
                .append(d("precipitation_probability_max", i)?.intOrNull ?: 0).append("%. ")
        }
        return sb.toString().trim()
    }

    private fun JsonObject.num(k: String) = this[k]?.jsonPrimitive?.doubleOrNull?.let { Math.round(it) } ?: "?"

    private fun describe(code: Int?): String = when (code) {
        0 -> "clear"
        1, 2 -> "partly cloudy"
        3 -> "overcast"
        45, 48 -> "fog"
        51, 53, 55, 56, 57 -> "drizzle"
        61, 63, 66 -> "rain"
        65, 67 -> "heavy rain"
        71, 73, 75, 77 -> "snow"
        80, 81 -> "showers"
        82 -> "heavy showers"
        95, 96, 99 -> "thunderstorms"
        null -> "unknown"
        else -> "mixed"
    }
}
