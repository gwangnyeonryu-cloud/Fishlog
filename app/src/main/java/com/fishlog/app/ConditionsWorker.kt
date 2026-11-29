package com.fishlog.app

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 낚시 시작·종료 때 그 장소의 날씨·바람·파도·수온·조위(물 높이)를 받아서 기록에 붙여요.
 * 인터넷이 없으면 연결될 때까지 기다렸다가 자동으로 받아와요.
 * 데이터: Open-Meteo (무료, 키 필요 없음)
 */
class ConditionsWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        val ctx = applicationContext
        val id = inputData.getString("id") ?: return Result.success()
        val t = Store.trip(ctx, id) ?: return Result.success()
        val lat = t.optDouble("lat", Double.NaN)
        val lon = t.optDouble("lon", Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return Result.success()

        val zone = ZoneId.of(ZONE)
        val startMs = t.optLong("start")
        val endMs = if (t.has("end")) t.optLong("end") else System.currentTimeMillis()
        val s = Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate()
        var e = Instant.ofEpochMilli(endMs).atZone(zone).toLocalDate()
        if (e < s) e = s
        if (ChronoUnit.DAYS.between(s, e) > 3) e = s.plusDays(3)

        return try {
            val w = fetch(lat, lon, s, e)
            Store.editTrips(ctx) { arr ->
                val i = Store.indexOf(arr, id)
                if (i >= 0) arr.getJSONObject(i).put("weather", w).remove("weatherError")
                Unit
            }
            TripEngine.changed()
            Result.success()
        } catch (_: Exception) {
            if (runAttemptCount < 4) {
                Result.retry()
            } else {
                Store.editTrips(ctx) { arr ->
                    val i = Store.indexOf(arr, id)
                    if (i >= 0) arr.getJSONObject(i).put("weatherError", true)
                    Unit
                }
                TripEngine.changed()
                Result.success()
            }
        }
    }

    companion object {
        private const val ZONE = "Asia/Seoul"

        fun enqueue(ctx: Context, tripId: String) {
            val req = OneTimeWorkRequestBuilder<ConditionsWorker>()
                .setInputData(workDataOf("id" to tripId))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("cond-$tripId", ExistingWorkPolicy.REPLACE, req)
        }

        private fun get(url: String): JSONObject {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            try {
                if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
                return JSONObject(c.inputStream.bufferedReader().readText())
            } finally {
                c.disconnect()
            }
        }

        private fun keep(o: JSONObject): JSONObject {
            val r = JSONObject()
            o.optJSONObject("hourly")?.let { r.put("hourly", it) }
            o.optJSONObject("daily")?.let { r.put("daily", it) }
            r.put("lat", o.optDouble("latitude")).put("lon", o.optDouble("longitude"))
            return r
        }

        fun fetch(lat: Double, lon: Double, s: LocalDate, e: LocalDate): JSONObject {
            val ll = String.format(Locale.US, "latitude=%.4f&longitude=%.4f", lat, lon)
            val tz = "timezone=Asia%2FSeoul"
            val today = LocalDate.now(ZoneId.of(ZONE))
            // 80일보다 오래된 낚시는 과거 기록(재분석) 데이터에서 가져와요.
            val old = ChronoUnit.DAYS.between(s, today) > 80
            val base = if (old) "https://archive-api.open-meteo.com/v1/archive" else "https://api.open-meteo.com/v1/forecast"
            val weather = get(
                "$base?$ll&$tz&start_date=$s&end_date=$e&wind_speed_unit=ms" +
                    "&hourly=temperature_2m,weather_code,wind_speed_10m,wind_direction_10m,wind_gusts_10m,precipitation,pressure_msl,cloud_cover" +
                    "&daily=sunrise,sunset"
            )
            // 조위는 만조·간조 시각을 찾기 위해 앞뒤로 하루씩 더 받아요.
            val marine = try {
                get(
                    "https://marine-api.open-meteo.com/v1/marine?$ll&$tz&cell_selection=sea" +
                        "&start_date=${s.minusDays(1)}&end_date=${e.plusDays(1)}" +
                        "&hourly=wave_height,wave_direction,wave_period,sea_surface_temperature,sea_level_height_msl"
                )
            } catch (_: Exception) {
                null
            }
            val r = JSONObject()
                .put("fetchedAt", System.currentTimeMillis())
                .put("forecast", keep(weather))
            if (marine != null) r.put("marine", keep(marine))
            return r
        }
    }
}
