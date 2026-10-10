package party.biatch.shiyi.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import party.biatch.shiyi.domain.EventRepeat
import party.biatch.shiyi.domain.MemoryEvent
import party.biatch.shiyi.domain.MemoryStore
import party.biatch.shiyi.domain.ReminderScheduler
import party.biatch.shiyi.domain.SettingsRepository
import party.biatch.shiyi.domain.TimeSource
import party.biatch.shiyi.engine.EventSchedule
import party.biatch.shiyi.engine.ReminderPlan
import java.time.Instant
import java.time.ZoneId

/**
 * 把数据库里的日程同步成系统闹钟：每年重复的事件过期就顺延，按当前设置重算提醒时刻，
 * 登记新的闹钟、取消不再需要的。任何改动（新增、撤销、删除记忆、改设置、开机）之后调用一次即可。
 */
class ReminderSync(
    private val context: Context,
    private val memories: MemoryStore,
    private val settings: SettingsRepository,
    private val time: TimeSource,
) {
    private val lock = Mutex()
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val prefs = context.getSharedPreferences("reminders", Context.MODE_PRIVATE)

    suspend fun sync() = lock.withLock {
        val config = settings.current()
        val now = time.now()
        val events = memories.activeUpcomingEvents().map { event ->
            val updated = EventSchedule.rollForward(event, config, now)
                ?: event.copy(remindAt = ReminderPlan.times(event, config, now))
            if (updated != event) memories.updateEvent(updated)
            updated
        }
        val wanted = events.flatMap { event -> event.remindAt.map { at -> reminderUri(event.id, at) } } +
            listOfNotNull(nextRollover(events, now.toInstant().toEpochMilli()))
        val previous = prefs.getStringSet(KEY, emptySet()).orEmpty()
        (previous - wanted.map(Uri::toString).toSet()).forEach { alarms.cancel(pending(Uri.parse(it))) }
        wanted.forEach { uri -> schedule(uri, uri.lastPathSegment!!.toLong()) }
        prefs.edit().putStringSet(KEY, wanted.map(Uri::toString).toSet()).apply()
    }

    /** 最早一个重复事件过去之后的时刻：到点再同步一次，顺延到明年并登记明年的提醒。 */
    private fun nextRollover(events: List<MemoryEvent>, now: Long): Uri? = events
        .filter { it.repeat != EventRepeat.NONE }
        .map { event ->
            val start = Instant.ofEpochMilli(event.startAt).atZone(ZoneId.of(event.zoneId))
            if (event.allDay) start.toLocalDate().plusDays(1).atTime(0, 5).atZone(start.zone).toInstant().toEpochMilli()
            else event.startAt + 60_000
        }
        .filter { it > now }.minOrNull()
        ?.let { Uri.parse("shiyi://rollover/$it") }

    private fun schedule(uri: Uri, at: Long) {
        val intent = pending(uri)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }
    }

    private fun pending(uri: Uri): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, ReminderReceiver::class.java).setData(uri),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private companion object {
        const val KEY = "scheduled"
        fun reminderUri(eventId: Long, at: Long): Uri = Uri.parse("shiyi://reminder/$eventId/$at")
    }
}

/** 引擎新增事件、撤销时调用；实际都交给 [ReminderSync] 整体同步。 */
class AlarmReminderScheduler(private val scope: CoroutineScope, private val sync: ReminderSync) : ReminderScheduler {
    override fun schedule(event: MemoryEvent) { scope.launch { sync.sync() } }
    override fun cancel(eventId: Long) { scope.launch { sync.sync() } }
}
