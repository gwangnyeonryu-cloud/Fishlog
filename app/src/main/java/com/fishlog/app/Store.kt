package com.fishlog.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 낚시 기록(trips.json)과 포인트(spots.json)를 휴대폰 안에 저장해요. */
object Store {
    private const val TRIPS = "trips.json"
    private const val SPOTS = "spots.json"
    private val lock = Any()

    private fun file(ctx: Context, name: String) = File(ctx.applicationContext.filesDir, name)

    private fun read(ctx: Context, name: String): JSONArray = try {
        val f = file(ctx, name)
        if (f.exists()) JSONArray(f.readText()) else JSONArray()
    } catch (_: Exception) {
        JSONArray()
    }

    private fun write(ctx: Context, name: String, arr: JSONArray) {
        val tmp = file(ctx, "$name.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(file(ctx, name))) {
            file(ctx, name).writeText(arr.toString())
            tmp.delete()
        }
    }

    fun trips(ctx: Context): JSONArray = synchronized(lock) { read(ctx, TRIPS) }
    fun spots(ctx: Context): JSONArray = synchronized(lock) { read(ctx, SPOTS) }

    fun <T> editTrips(ctx: Context, block: (JSONArray) -> T): T = synchronized(lock) {
        val arr = read(ctx, TRIPS)
        val r = block(arr)
        write(ctx, TRIPS, arr)
        r
    }

    fun <T> editSpots(ctx: Context, block: (JSONArray) -> T): T = synchronized(lock) {
        val arr = read(ctx, SPOTS)
        val r = block(arr)
        write(ctx, SPOTS, arr)
        r
    }

    fun indexOf(arr: JSONArray, id: String): Int {
        for (i in 0 until arr.length()) {
            if (arr.optJSONObject(i)?.optString("id") == id) return i
        }
        return -1
    }

    fun trip(ctx: Context, id: String): JSONObject? {
        val arr = trips(ctx)
        val i = indexOf(arr, id)
        return if (i >= 0) arr.getJSONObject(i) else null
    }

    fun spot(ctx: Context, id: String): JSONObject? {
        if (id.isEmpty()) return null
        val arr = spots(ctx)
        val i = indexOf(arr, id)
        return if (i >= 0) arr.getJSONObject(i) else null
    }

    fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("fishlog", Context.MODE_PRIVATE)

    fun photosDir(ctx: Context): File =
        File(ctx.applicationContext.filesDir, "photos").apply { mkdirs() }

    /** 포인트에 몇 분 머물러야 낚시로 볼지 (지나가는 길에 기록되지 않도록) */
    fun loiterMin(ctx: Context): Int = prefs(ctx).getInt("loiterMin", 10)
    fun defaultRadius(ctx: Context): Int = prefs(ctx).getInt("radius", 300)

    fun settings(ctx: Context): JSONObject = JSONObject()
        .put("loiterMin", loiterMin(ctx))
        .put("radius", defaultRadius(ctx))
}
