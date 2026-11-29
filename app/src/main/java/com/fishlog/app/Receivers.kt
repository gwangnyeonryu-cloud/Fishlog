package com.fishlog.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent

/** 구글 위치 서비스가 "포인트에 머무는 중 / 포인트를 벗어남"을 알려주면 여기로 와요. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ev = GeofencingEvent.fromIntent(intent) ?: return
        if (ev.hasError()) return
        val ids = ev.triggeringGeofences?.map { it.requestId } ?: return
        val transition = ev.geofenceTransition
        val ctx = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                when (transition) {
                    Geofence.GEOFENCE_TRANSITION_DWELL -> ids.firstOrNull()?.let { TripEngine.onDwell(ctx, it) }
                    Geofence.GEOFENCE_TRANSITION_EXIT -> ids.forEach { TripEngine.onExit(ctx, it) }
                }
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }.start()
    }
}

/** 알림의 "낚시 아니에요" 버튼: 자동으로 만들어진 기록을 지워요. */
class TripActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CANCEL) return
        val id = intent.getStringExtra("tripId") ?: return
        val ctx = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                TripEngine.delete(ctx, id)
                NotificationManagerCompat.from(ctx).cancel(Notify.ID_TRIP)
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        const val ACTION_CANCEL = "com.fishlog.app.CANCEL_TRIP"
    }
}

/** 재부팅·앱 업데이트 뒤에는 포인트 감시가 사라지므로 다시 등록해요. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Geo.registerAll(context.applicationContext, force = true)
        }
    }
}
