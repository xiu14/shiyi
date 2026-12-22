package party.biatch.shiyi.reminder

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import party.biatch.shiyi.MainActivity
import party.biatch.shiyi.R
import party.biatch.shiyi.ShiyiApp
import party.biatch.shiyi.domain.EventRepeat
import party.biatch.shiyi.domain.EventStatus
import party.biatch.shiyi.domain.MemoryEvent
import party.biatch.shiyi.engine.EventPlanner
import party.biatch.shiyi.engine.Lunar
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** 提醒闹钟（shiyi://reminder/<事件>/<时刻>）与顺延闹钟（shiyi://rollover/<时刻>）。 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as ShiyiApp).container
        val segments = intent.data?.pathSegments.orEmpty()
        // 先登记送达，之后的同步就不会把它当成错过的提醒补发，也不会因闹钟提前响而重新登记
        if (intent.data?.host == "reminder" && segments.size == 2) container.reminderSync.markFired(intent.data!!)
        val pending = goAsync()
        receiverScope.launch {
            try {
                if (intent.data?.host == "reminder" && segments.size == 2) {
                    val event = container.memories.getEvent(segments[0].toLong())
                    val memory = event?.let { container.memories.get(it.memoryId) }
                    if (event != null && event.status == EventStatus.UPCOMING && !event.remindMuted && memory?.active == true) Reminders.notify(context, event, container.time.now())
                }
                container.reminderSync.sync()
            } finally {
                pending.finish()
            }
        }
    }
}

/** 开机、App 更新、改时间或时区后系统闹钟会丢失或错位，重新同步。 */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        receiverScope.launch {
            try {
                (context.applicationContext as ShiyiApp).container.reminderSync.sync()
            } finally {
                pending.finish()
            }
        }
    }
}

object Reminders {
    const val CHANNEL = "reminders"

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "日程提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "记下的日程、生日和纪念日到点提醒"
            })
        }
    }

    fun canNotify(context: Context): Boolean =
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun notify(context: Context, event: MemoryEvent, now: ZonedDateTime) {
        if (!canNotify(context)) return
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(event.title)
            .setContentText(describe(event, now))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify((event.id % Int.MAX_VALUE).toInt(), notification)
        } catch (_: SecurityException) {
            // 权限在检查之后被撤销
        }
    }

    /** 例：「明天 15:00 · 徐汇」「明天 · 农历八月十五（9月25日 周五）· 每年」「1 小时后 · 15:00」。 */
    fun describe(event: MemoryEvent, now: ZonedDateTime): String {
        val start = Instant.ofEpochMilli(event.startAt).atZone(ZoneId.of(event.zoneId))
        val days = ChronoUnit.DAYS.between(now.withZoneSameInstant(start.zone).toLocalDate(), start.toLocalDate())
        val clock = if (event.allDay) "" else " %02d:%02d".format(start.hour, start.minute)
        val minutes = ChronoUnit.MINUTES.between(now, start)
        val whenText = when {
            !event.allDay && minutes in 0..54 -> "$minutes 分钟后$clock"
            !event.allDay && minutes in 55..90 -> "1 小时后$clock"
            days == 0L -> "今天$clock"
            days == 1L -> "明天$clock"
            days == 2L -> "后天$clock"
            else -> "${days} 天后$clock"
        }
        val date = "${start.monthValue}月${start.dayOfMonth}日 ${EventPlanner.weekdayLabel(start.dayOfWeek)}"
        val lunar = event.lunarMonth?.let { m -> event.lunarDay?.let { d -> Lunar.label(m, d, event.lunarLeap) } }
        return listOfNotNull(
            whenText,
            if (lunar != null) "$lunar（$date）" else date,
            event.location?.takeIf { it.isNotBlank() },
            "每年".takeIf { event.repeat != EventRepeat.NONE },
        ).joinToString(" · ")
    }
}
