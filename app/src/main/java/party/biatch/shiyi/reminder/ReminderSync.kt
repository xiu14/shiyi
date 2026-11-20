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
import party.biatch.shiyi.domain.EventStatus
import party.biatch.shiyi.domain.MemoryEvent
import party.biatch.shiyi.domain.MemoryStore
import party.biatch.shiyi.domain.ReminderScheduler
import party.biatch.shiyi.domain.SettingsRepository
import party.biatch.shiyi.domain.TimeSource
import party.biatch.shiyi.engine.EventSchedule
import party.biatch.shiyi.engine.ReminderPlan
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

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

    /** 提醒闹钟到点时由 [ReminderReceiver] 先登记，[sync] 据此区分「已送达」和「错过了」。 */
    fun markFired(uri: Uri) = synchronized(prefs) {
        prefs.edit().putStringSet(FIRED, prefs.getStringSet(FIRED, emptySet()).orEmpty() + uri.toString()).commit()
    }

    suspend fun sync() = lock.withLock {
        val config = settings.current()
        val now = time.now()
        val nowMillis = now.toInstant().toEpochMilli()
        val previous = prefs.getStringSet(KEY, emptySet()).orEmpty()
        val fired = synchronized(prefs) { prefs.getStringSet(FIRED, emptySet()).orEmpty() }
        notifyMissed(previous - fired, now)
        val events = memories.activeUpcomingEvents().map { event ->
            val updated = EventSchedule.rollForward(event, config, now)
                ?: event.copy(remindAt = ReminderPlan.times(event, config, now))
            if (updated != event) memories.updateEvent(updated)
            updated
        }
        // ColorOS 会让闹钟提前几分钟响：已送达的提醒即使时刻未到也不再登记，否则会再响一次
        val wanted = events.flatMap { event -> event.remindAt.map { at -> reminderUri(event.id, at) } }
            .filterNot { it.toString() in fired } +
            listOfNotNull(nextRollover(events, nowMillis))
        (previous - wanted.map(Uri::toString).toSet()).forEach { alarms.cancel(pending(Uri.parse(it))) }
        wanted.forEach { uri -> schedule(uri, uri.lastPathSegment!!.toLong()) }
        synchronized(prefs) {
            // 送达记录只留到提醒时刻过去为止
            val keepFired = prefs.getStringSet(FIRED, emptySet()).orEmpty()
                .filter { reminderTarget(Uri.parse(it))?.let { (_, at) -> at > nowMillis } == true }.toSet()
            prefs.edit().putStringSet(KEY, wanted.map(Uri::toString).toSet()).putStringSet(FIRED, keepFired).apply()
        }
    }

    /**
     * 上次登记、时刻已过却没送达的提醒（App 被系统拦下没能启动、关机等）：12 小时内的补发一条，
     * 日程本身已经过去的不补。同一个日程只补一条。
     */
    private suspend fun notifyMissed(candidates: Set<String>, now: ZonedDateTime) {
        val nowMillis = now.toInstant().toEpochMilli()
        val eventIds = candidates.mapNotNull { reminderTarget(Uri.parse(it)) }
            .filter { (_, at) -> at <= nowMillis && at > nowMillis - MISSED_WINDOW_MS }
            .map { (eventId, _) -> eventId }.distinct()
        for (id in eventIds) {
            val event = memories.getEvent(id) ?: continue
            if (event.status != EventStatus.UPCOMING || event.remindMuted || memories.get(event.memoryId)?.active != true) continue
            val start = Instant.ofEpochMilli(event.startAt).atZone(ZoneId.of(event.zoneId))
            val over = if (event.allDay) start.toLocalDate().isBefore(now.withZoneSameInstant(start.zone).toLocalDate())
                else start.isBefore(now)
            if (!over) Reminders.notify(context, event, now)
        }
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
        const val FIRED = "fired"
        const val MISSED_WINDOW_MS = 12 * 60 * 60 * 1000L
        fun reminderUri(eventId: Long, at: Long): Uri = Uri.parse("shiyi://reminder/$eventId/$at")

        /** shiyi://reminder/<事件>/<时刻> → (事件 id, 时刻)；顺延闹钟等其他 URI 返回 null。 */
        fun reminderTarget(uri: Uri): Pair<Long, Long>? {
            if (uri.host != "reminder" || uri.pathSegments.size != 2) return null
            val eventId = uri.pathSegments[0].toLongOrNull() ?: return null
            val at = uri.pathSegments[1].toLongOrNull() ?: return null
            return eventId to at
        }
    }
}

/** 引擎新增事件、撤销时调用；实际都交给 [ReminderSync] 整体同步。 */
class AlarmReminderScheduler(private val scope: CoroutineScope, private val sync: ReminderSync) : ReminderScheduler {
    override fun schedule(event: MemoryEvent) { scope.launch { sync.sync() } }
    override fun cancel(eventId: Long) { scope.launch { sync.sync() } }
}
