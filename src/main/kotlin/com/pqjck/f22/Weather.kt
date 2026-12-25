package com.pqjck.f22

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Judged against the limits in the F22 manual: 22 mph wind, 32 to 104 F, no rain, snow or fog. */
class Weather(val tempF: Double, val wind: Double, val gust: Double, val wet: Double, val code: Int, val sunrise: LocalDateTime?, val sunset: LocalDateTime?, val at: LocalDateTime) {
    enum class Level { GO, CAREFUL, NO }

    val sky get() = when (code) {
        0, 1 -> "Clear"; 2 -> "Partly cloudy"; 3 -> "Cloudy"; 45, 48 -> "Fog"; in 51..57 -> "Drizzle"; in 61..67 -> "Rain"
        in 71..77 -> "Snow"; in 80..82 -> "Showers"; 85, 86 -> "Snow showers"; in 95..99 -> "Thunderstorm"; else -> "Unknown"
    }
    private val dark get() = sunset != null && sunrise != null && (at.isAfter(sunset) || at.isBefore(sunrise))
    private val minutesLeft get() = if (sunset == null || dark) null else Duration.between(at, sunset).toMinutes()

    fun verdict(): Triple<Level, String, String> = when {
        code in 95..99 -> Triple(Level.NO, "Don't fly", "There's a thunderstorm.")
        code >= 45 || wet > 0 -> Triple(Level.NO, "Don't fly", "The F22 can't fly in rain, snow or fog.")
        wind >= 22 || gust >= 22 -> Triple(Level.NO, "Too windy", "The F22 is only made for winds up to 22 mph.")
        tempF < 32 -> Triple(Level.NO, "Too cold", "The F22 is made for 32°F and up. Cold batteries die early.")
        tempF > 104 -> Triple(Level.NO, "Too hot", "The F22 is made for 104°F and below.")
        dark -> Triple(Level.NO, "It's dark", "Wait for daylight so you can see the drone.")
        wind >= 14 || gust >= 17 -> Triple(Level.CAREFUL, "Windy, so be careful", "Stay low and close. Fly into the wind first, so it helps you home.")
        minutesLeft?.let { it < 30 } == true -> Triple(Level.CAREFUL, "Getting dark", "You have about $minutesLeft minutes of daylight.")
        tempF < 41 -> Triple(Level.CAREFUL, "Cold, so be careful", "Batteries run out sooner in the cold. Keep it short.")
        else -> Triple(Level.GO, "Good to fly", "Within what the F22 can handle.")
    }

    fun rows(): List<Pair<String, String>> {
        val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
        val left = minutesLeft
        return listOf("Wind" to "%.0f mph, gusts to %.0f".format(Locale.US, wind, gust), "Temperature" to "%.0f°F".format(Locale.US, tempF), "Sky" to sky,
            "Sunset" to when { sunset == null -> "Unknown"; left == null -> "${sunset.format(clock)}, it's dark now"
                left >= 60 -> "${sunset.format(clock)}, in ${left / 60} h ${left % 60} m"; else -> "${sunset.format(clock)}, in $left min" })
    }

    companion object {
        /** Rounded to about half a mile: plenty for weather, and it keeps the exact spot private. */
        fun url(lat: Double, lon: Double) = "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f".format(Locale.US, lat, lon) +
            "&current=temperature_2m,precipitation,weather_code,wind_speed_10m,wind_gusts_10m&daily=sunrise,sunset" +
            "&temperature_unit=fahrenheit&wind_speed_unit=mph&timezone=auto&forecast_days=1"

        fun parse(json: String, now: LocalDateTime): Weather {
            val o = JSONObject(json); val c = o.getJSONObject("current"); val d = o.optJSONObject("daily")
            fun day(k: String) = d?.optJSONArray(k)?.optString(0)?.let { try { LocalDateTime.parse(it) } catch (_: Exception) { null } }
            return Weather(c.getDouble("temperature_2m"), c.getDouble("wind_speed_10m"), c.getDouble("wind_gusts_10m"),
                c.optDouble("precipitation", 0.0).let { if (it.isNaN()) 0.0 else it }, c.optInt("weather_code", -1), day("sunrise"), day("sunset"), now)
        }

        fun fetch(url: String): Weather {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 10000
            try {
                if (c.responseCode != 200) throw java.io.IOException("weather service said ${c.responseCode}")
                return parse(c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8), LocalDateTime.now())
            } finally { c.disconnect() }
        }
    }
}
