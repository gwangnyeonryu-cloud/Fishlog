package com.fishlog.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.util.Locale

/**
 * 지오펜싱: GPS를 계속 켜두지 않고, 휴대폰이 원래 쓰는 기지국·Wi-Fi 위치로
 * "등록한 포인트 원 안에 들어왔는지"만 시스템이 대신 지켜봐 줘요.
 */
object Geo {
    private const val MAX_FENCES = 100

    fun hasFine(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackground(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun pendingIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, GeofenceReceiver::class.java),
        // 지오펜싱은 시스템이 내용을 채워 넣어야 해서 MUTABLE 이어야 해요.
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    )

    private fun signature(ctx: Context): String {
        val spots = Store.spots(ctx)
        val sb = StringBuilder("${Store.loiterMin(ctx)}|${hasBackground(ctx)}|")
        for (i in 0 until spots.length()) {
            val s = spots.optJSONObject(i) ?: continue
            sb.append(s.optString("id")).append(',').append(s.optDouble("lat")).append(',')
                .append(s.optDouble("lon")).append(',').append(s.optInt("radius")).append(',')
                .append(s.optBoolean("auto", true)).append(';')
        }
        return sb.toString()
    }

    /** 포인트 목록이 바뀌었을 때(또는 force) 감시 목록을 새로 등록해요. */
    @SuppressLint("MissingPermission")
    fun registerAll(ctx: Context, force: Boolean = false) {
        val sig = signature(ctx)
        val prefs = Store.prefs(ctx)
        if (!force && prefs.getString("geoSig", "") == sig) return
        if (!hasFine(ctx) || !hasBackground(ctx)) {
            prefs.edit().putString("geoSig", "").apply()
            return
        }

        val client = LocationServices.getGeofencingClient(ctx)
        val pi = pendingIntent(ctx)
        val loiterMs = Store.loiterMin(ctx) * 60_000
        val spots = Store.spots(ctx)
        val fences = mutableListOf<Geofence>()
        for (i in 0 until spots.length()) {
            val s = spots.optJSONObject(i) ?: continue
            if (!s.optBoolean("auto", true)) continue
            if (fences.size >= MAX_FENCES) break
            fences.add(
                Geofence.Builder()
                    .setRequestId(s.optString("id"))
                    .setCircularRegion(
                        s.optDouble("lat"), s.optDouble("lon"),
                        s.optInt("radius", Store.defaultRadius(ctx)).coerceIn(100, 3000).toFloat()
                    )
                    .setExpirationDuration(Geofence.NEVER_EXPIRE)
                    .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_DWELL or Geofence.GEOFENCE_TRANSITION_EXIT)
                    .setLoiteringDelay(loiterMs)
                    // 몇 분 늦게 알려줘도 괜찮다고 알려서 배터리를 아껴요.
                    .setNotificationResponsiveness(3 * 60_000)
                    .build()
            )
        }

        client.removeGeofences(pi).addOnCompleteListener {
            if (fences.isEmpty()) {
                prefs.edit().putString("geoSig", sig).apply()
                return@addOnCompleteListener
            }
            try {
                val req = GeofencingRequest.Builder()
                    .setInitialTrigger(0)
                    .addGeofences(fences)
                    .build()
                client.addGeofences(req, pi)
                    .addOnSuccessListener { prefs.edit().putString("geoSig", sig).apply() }
                    .addOnFailureListener { prefs.edit().putString("geoSig", "").apply() }
            } catch (_: SecurityException) {
            }
        }
    }

    /** 지금 위치를 한 번만 정확하게 받아와요 (낚시 시작·포인트 등록 버튼용). */
    @SuppressLint("MissingPermission")
    fun current(ctx: Context, cb: (Location?) -> Unit) {
        if (!hasFine(ctx)) {
            cb(null)
            return
        }
        try {
            LocationServices.getFusedLocationProviderClient(ctx)
                .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token)
                .addOnSuccessListener { cb(it) }
                .addOnFailureListener { cb(null) }
        } catch (_: Exception) {
            cb(null)
        }
    }

    /** 좌표 → "○○항" 같은 지명 (안 되면 빈 문자열). 백그라운드 스레드에서 불러요. */
    @Suppress("DEPRECATION")
    fun placeName(ctx: Context, lat: Double, lon: Double): String = try {
        if (!Geocoder.isPresent()) "" else {
            val a = Geocoder(ctx, Locale.KOREA).getFromLocation(lat, lon, 1)?.firstOrNull()
            if (a == null) "" else listOfNotNull(a.locality ?: a.subAdminArea, a.thoroughfare ?: a.subLocality)
                .distinct().joinToString(" ")
        }
    } catch (_: Exception) {
        ""
    }
}
