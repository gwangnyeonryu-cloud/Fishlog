package com.fishlog.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 낚시 시작·종료를 처리해요. 자동(포인트 도착/이탈)과 수동(버튼) 모두 여기를 거쳐요. */
object TripEngine {
    /** 잠깐 차에 다녀오는 등으로 포인트를 벗어났다가 이 시간 안에 돌아오면 같은 낚시로 이어서 기록해요. */
    private const val REOPEN_MS = 40 * 60 * 1000L

    /** 앱 화면이 떠 있을 때 화면을 새로 그리게 하는 신호 */
    @Volatile
    var listener: (() -> Unit)? = null

    fun changed() {
        try {
            listener?.invoke()
        } catch (_: Exception) {
        }
    }

    fun activeIn(arr: JSONArray): JSONObject? {
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            if (t.optString("status") == "active") return t
        }
        return null
    }

    fun active(ctx: Context): JSONObject? = activeIn(Store.trips(ctx))

    /** 새 낚시 기록을 시작해요. 이미 진행 중인 기록이 있으면 그 id를 돌려줘요. */
    fun start(ctx: Context, lat: Double, lon: Double, spot: JSONObject?, startMs: Long, auto: Boolean): String {
        var created = false
        val id = Store.editTrips(ctx) { arr ->
            val running = activeIn(arr)
            if (running != null) {
                running.optString("id")
            } else {
                val newId = "t$startMs"
                val t = JSONObject()
                    .put("id", newId)
                    .put("start", startMs)
                    .put("status", "active")
                    .put("auto", auto)
                    .put("lat", lat)
                    .put("lon", lon)
                    .put("spotId", spot?.optString("id") ?: "")
                    .put("spotName", spot?.optString("name") ?: "")
                    .put("catches", JSONArray())
                    .put("photos", JSONArray())
                    .put("notes", "")
                    .put("tackle", "")
                    .put("rating", 0)
                arr.put(t)
                created = true
                newId
            }
        }
        if (created) ConditionsWorker.enqueue(ctx, id)
        changed()
        return id
    }

    fun end(ctx: Context, id: String, endMs: Long): JSONObject? {
        val t = Store.editTrips(ctx) { arr ->
            val i = Store.indexOf(arr, id)
            if (i < 0) {
                null
            } else {
                val trip = arr.getJSONObject(i)
                trip.put("status", "done").put("end", maxOf(endMs, trip.optLong("start") + 60_000))
                trip
            }
        }
        if (t != null) ConditionsWorker.enqueue(ctx, id)
        changed()
        return t
    }

    fun delete(ctx: Context, id: String) {
        val photos = Store.editTrips(ctx) { arr ->
            val i = Store.indexOf(arr, id)
            if (i < 0) {
                null
            } else {
                val p = arr.getJSONObject(i).optJSONArray("photos")
                arr.remove(i)
                p
            }
        }
        if (photos != null) {
            val dir = Store.photosDir(ctx)
            for (k in 0 until photos.length()) {
                java.io.File(dir, java.io.File(photos.optString(k)).name).delete()
            }
        }
        changed()
    }

    /** 포인트 안에 일정 시간 머물렀어요 → 낚시 시작 */
    fun onDwell(ctx: Context, spotId: String) {
        val spot = Store.spot(ctx, spotId) ?: return
        if (!spot.optBoolean("auto", true)) return
        val now = System.currentTimeMillis()
        val loiterMs = Store.loiterMin(ctx) * 60_000L

        val result = Store.editTrips(ctx) { arr ->
            if (activeIn(arr) != null) return@editTrips "skip"
            var last: JSONObject? = null
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                if (t.optString("spotId") == spotId && t.optLong("end", 0) > (last?.optLong("end", 0) ?: 0)) last = t
            }
            if (last != null && now - last.optLong("end") < REOPEN_MS + loiterMs) {
                last.put("status", "active")
                last.remove("end")
                "reopen"
            } else {
                "new"
            }
        }
        when (result) {
            "new" -> {
                val id = start(
                    ctx, spot.optDouble("lat"), spot.optDouble("lon"), spot,
                    now - loiterMs, true
                )
                Notify.started(ctx, id, spot.optString("name"))
            }
            "reopen" -> changed()
        }
    }

    /** 포인트를 벗어났어요 → 그 포인트에서 진행 중인 낚시를 끝내요 */
    fun onExit(ctx: Context, spotId: String) {
        val running = active(ctx) ?: return
        if (running.optString("spotId") != spotId) return
        val t = end(ctx, running.optString("id"), System.currentTimeMillis()) ?: return
        Notify.ended(ctx, t)
    }
}
