package com.fishlog.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject

object Notify {
    private const val CHANNEL = "trip"
    const val ID_TRIP = 2001

    private fun ready(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, ctx.getString(R.string.channel_name), NotificationManager.IMPORTANCE_DEFAULT)
        )
        return true
    }

    private fun open(ctx: Context, tripId: String): PendingIntent = PendingIntent.getActivity(
        ctx, tripId.hashCode(),
        Intent(ctx, MainActivity::class.java)
            .putExtra("tripId", tripId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun show(ctx: Context, b: NotificationCompat.Builder) {
        try {
            NotificationManagerCompat.from(ctx).notify(ID_TRIP, b.build())
        } catch (_: SecurityException) {
        }
    }

    fun started(ctx: Context, tripId: String, spotName: String) {
        if (!ready(ctx)) return
        val cancel = PendingIntent.getBroadcast(
            ctx, 1,
            Intent(ctx, TripActionReceiver::class.java)
                .setAction(TripActionReceiver.ACTION_CANCEL)
                .putExtra("tripId", tripId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        show(
            ctx, NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_fish)
                .setColor(0xFF0E4D64.toInt())
                .setContentTitle("🎣 ${spotName.ifEmpty { "낚시 포인트" }} 도착")
                .setContentText("낚시 기록을 시작했어요. 떠나면 자동으로 끝나요.")
                .setContentIntent(open(ctx, tripId))
                .addAction(0, "낚시 아니에요", cancel)
                .setAutoCancel(true)
        )
    }

    fun ended(ctx: Context, trip: JSONObject) {
        if (!ready(ctx)) return
        val ms = trip.optLong("end") - trip.optLong("start")
        val h = ms / 3_600_000
        val m = (ms / 60_000) % 60
        val dur = if (h > 0) "${h}시간 ${m}분" else "${m}분"
        show(
            ctx, NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_fish)
                .setColor(0xFF0E4D64.toInt())
                .setContentTitle("낚시 끝 — $dur")
                .setContentText("조과와 사진을 남겨서 오늘의 낚시 일기를 완성해 보세요.")
                .setContentIntent(open(ctx, trip.optString("id")))
                .setAutoCancel(true)
        )
    }
}
